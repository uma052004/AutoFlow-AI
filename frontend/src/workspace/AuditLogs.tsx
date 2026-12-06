import { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { ApiError, label, request } from './api';
import { Notice, useDateTime, useLoad } from './ui';
import type { Scope } from './ui';

type Event = { id: string; event: string; occurredAt: string };
type Page = { events: Event[]; next: string | null };
type AuditDetail = {
  id: string;
  action: string;
  timestamp: string;
  resourceType: string;
  resourceId: string | null;
  correlationId: string | null;
  actor: {
    kind: 'HUMAN' | 'SYSTEM' | 'WORKER' | 'UNKNOWN';
    memberId?: string;
    email?: string;
    role?: string;
    initiatedByMemberId?: string;
    recordedMemberId?: string;
  };
  metadata: {
    enquiryId?: string;
    workflowRunId?: string;
    previousStatus?: string;
    nextStatus?: string;
    approvalRevision?: number;
  };
};

const actorNames = { HUMAN: 'Human', SYSTEM: 'System', WORKER: 'Background worker', UNKNOWN: 'Unknown' };

export function AuditLogs({ scope }: { scope: Scope }) {
  return <AuditWorkspace key={scope.api} endpoint={scope.api + '/audit-events'}/>;
}

function AuditWorkspace({ endpoint }: { endpoint: string }) {
  const actions = useLoad<string[]>(endpoint + '/actions');
  const [filters, setFilters] = useState('');
  const [generation, setGeneration] = useState(0);
  const [invalidRange, setInvalidRange] = useState(false);

  function apply(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const values = new FormData(event.currentTarget);
    const start = String(values.get('startDate') ?? '');
    const end = String(values.get('endDate') ?? '');
    setInvalidRange(Boolean(start && end && start > end));
    if (start && end && start > end) return;
    const query = new URLSearchParams();
    for (const name of ['search', 'action', 'startDate', 'endDate']) {
      const value = String(values.get(name) ?? '').trim();
      if (value) query.set(name, value);
    }
    setFilters(query.toString());
    setGeneration(value => value + 1);
  }

  return <section className="ws-panel" aria-label="Activity events">
    <header className="ws-panel-header">
      <div><h2>Activity history</h2><p>Date filters use UTC calendar days.</p></div>
      <AuditExport key={generation} endpoint={endpoint} filters={filters}/>
    </header>
    <form className="kb-filters" onSubmit={apply} onReset={() => {
      setFilters(''); setInvalidRange(false); setGeneration(value => value + 1);
    }}>
      <label>Search activity<input type="search" name="search" maxLength={36}
        placeholder="Event ID or enquiry status" aria-describedby="audit-search-help"/>
        <small id="audit-search-help">Enter a full event ID or a status such as AWAITING_APPROVAL.</small>
      </label>
      <label>Action<select name="action" disabled={!actions.data}>
        <option value="">All actions</option>
        {actions.data?.map(action => <option key={action} value={action}>{label(action)}</option>)}
      </select></label>
      <label>Start date<input type="date" name="startDate"/></label>
      <label>End date<input type="date" name="endDate"/></label>
      <button className="ws-button" type="submit">Apply filters</button>
      <button className="ws-button ws-outline" type="reset">Clear filters</button>
    </form>
    {actions.error && <Notice error retry={actions.retry}>Action types could not be loaded.</Notice>}
    {invalidRange && <Notice error>End date must be on or after the start date.</Notice>}
    <AuditList key={generation} endpoint={endpoint} filters={filters}/>
  </section>;
}

function AuditExport({ endpoint, filters }: { endpoint: string; filters: string }) {
  const active = useRef<AbortController>(null);
  const [pending, setPending] = useState(false);
  const [feedback, setFeedback] = useState<{ message: string; error?: boolean }>();

  useEffect(() => () => active.current?.abort(), []);

  async function download() {
    if (active.current) return;
    const controller = new AbortController();
    active.current = controller;
    setPending(true);
    setFeedback(undefined);
    try {
      const query = filters ? '?' + filters : '';
      const response = await request(endpoint + '/export' + query, { signal: controller.signal });
      if (response.status === 204) {
        setFeedback({ message: 'No matching activity events to export.' });
        return;
      }
      if (!response.headers.get('Content-Type')?.startsWith('text/csv')) {
        throw new Error('The server did not return a CSV file.');
      }
      const file = await response.blob();
      if (controller.signal.aborted) return;
      const link = document.createElement('a');
      const url = URL.createObjectURL(file);
      link.href = url;
      link.download = 'audit-events.csv';
      document.body.append(link);
      link.click();
      link.remove();
      window.setTimeout(() => URL.revokeObjectURL(url), 30_000);
      setFeedback({ message: 'CSV download started.' });
    } catch (failure) {
      if (controller.signal.aborted) return;
      if (failure instanceof ApiError && failure.status === 401) window.location.replace('/#signin');
      else setFeedback({ message: 'Could not export activity events. Try again.', error: true });
    } finally {
      active.current = null;
      if (!controller.signal.aborted) setPending(false);
    }
  }

  return <div className="audit-export">
    <button className="ws-button ws-outline" type="button" aria-disabled={pending}
      onClick={() => void download()}>{pending ? 'Exporting…' : 'Export CSV'}</button>
    {feedback && <p role={feedback.error ? 'alert' : 'status'}>{feedback.message}</p>}
    {pending && <span className="audit-export-status" role="status">Preparing CSV download.</span>}
  </div>;
}

function AuditList({ endpoint, filters }: { endpoint: string; filters: string }) {
  const [page, setPage] = useState<Page>();
  const [pending, setPending] = useState<{ cursor?: string } | undefined>({});
  const [error, setError] = useState('');
  const [failedCursor, setFailedCursor] = useState<string>();

  useEffect(() => {
    if (!pending) return;
    const controller = new AbortController();
    async function load() {
      const query = new URLSearchParams(filters);
      query.set('limit', '25');
      if (pending?.cursor) query.set('cursor', pending.cursor);
      const response = await request(endpoint + '?' + query, { signal: controller.signal });
      const events: Event[] = await response.json();
      if (controller.signal.aborted) return;
      setPage(previous => ({
        events: pending?.cursor && previous ? [...previous.events, ...events] : events,
        next: response.headers.get('X-Next-Cursor'),
      }));
    }
    void load().catch(failure => {
      if (controller.signal.aborted) return;
      if (failure instanceof ApiError && failure.status === 401) window.location.replace('/#signin');
      else {
        setError(failure instanceof Error ? failure.message : 'Unable to load activity events.');
        setFailedCursor(pending.cursor);
      }
    }).finally(() => { if (!controller.signal.aborted) setPending(undefined); });
    return () => controller.abort();
  }, [endpoint, filters, pending]);

  function fetchPage(cursor?: string) {
    setError('');
    setPending({ cursor });
  }

  return <>
    {error && <Notice error retry={() => fetchPage(failedCursor)}>{error}</Notice>}
    {!page && pending && <Notice>Loading activity events…</Notice>}
    {page && !page.events.length && <Notice>{filters ? 'No activity events match these filters.' : 'No activity events yet.'}</Notice>}
    {page && page.events.length > 0 && <>
      <ul className="audit-records">{page.events.map(item =>
        <li key={item.id}><AuditRecord item={item} endpoint={endpoint}/></li>)}</ul>
      <div className="ws-panel-header">
        <p role="status">{page.events.length} events shown · {page.next ? 'More events available' : 'End of results'}</p>
        {page.next && !error && <button className="ws-button ws-outline" disabled={Boolean(pending)}
          onClick={() => fetchPage(page.next ?? undefined)}>{pending ? 'Loading…' : 'Load more'}</button>}
      </div>
    </>}
  </>;
}

function AuditRecord({ item, endpoint }: { item: Event; endpoint: string }) {
  const dateTime = useDateTime();
  const [open, setOpen] = useState(false);
  const toggle = useRef<HTMLButtonElement>(null);
  const panelId = 'audit-detail-' + item.id;
  return <>
    <button ref={toggle} type="button" className="audit-toggle" aria-expanded={open} aria-controls={panelId}
      onClick={() => setOpen(value => !value)}>
      <span aria-hidden="true">{open ? '▾' : '▸'}</span>
      <strong>{label(item.event)}</strong>
      <time dateTime={item.occurredAt}>{dateTime(item.occurredAt)}</time>
    </button>
    <div id={panelId} hidden={!open}>
      {open && <AuditRecordDetail path={endpoint + '/' + item.id} restoreFocus={() => toggle.current?.focus()}/>}
    </div>
  </>;
}

function AuditRecordDetail({ path, restoreFocus }: { path: string; restoreFocus: () => void }) {
  const dateTime = useDateTime();
  const { data, error, retry } = useLoad<AuditDetail>(path);
  if (error) return <Notice error retry={() => {
    restoreFocus();
    retry();
  }}>{error}</Notice>;
  if (!data) return <Notice>Loading event details…</Notice>;

  const { actor, metadata } = data;
  const fields: [string, string | number][] = [
    ['Event ID', data.id], ['Action', label(data.action)], ['Timestamp', dateTime(data.timestamp)],
    ['Actor type', actorNames[actor.kind] ?? 'Unknown'],
    ['Resource type', data.resourceType === 'UNKNOWN' ? 'Not recorded' : label(data.resourceType)],
    ['Resource ID', data.resourceId ?? 'Not recorded'], ['Correlation ID', data.correlationId ?? 'Not recorded'],
  ];
  if (actor.kind === 'HUMAN') fields.push(
    ['Actor email', actor.email ?? 'Not recorded'], ['Actor member ID', actor.memberId ?? 'Not recorded'],
    ['Recorded role', actor.role ? label(actor.role) : 'Not recorded'],
  );
  if (actor.kind === 'WORKER') fields.push(['Initiated by member ID', actor.initiatedByMemberId ?? 'Not recorded']);
  if (actor.kind === 'UNKNOWN') fields.push(['Recorded member reference', actor.recordedMemberId ?? 'Not recorded']);
  const context: [string, string | number][] = [];
  if (metadata.enquiryId) context.push(['Related enquiry ID', metadata.enquiryId]);
  if (metadata.workflowRunId) context.push(['Related workflow run ID', metadata.workflowRunId]);
  if (metadata.previousStatus) context.push(['Previous status', label(metadata.previousStatus)]);
  if (metadata.nextStatus) context.push(['Next status', label(metadata.nextStatus)]);
  if (metadata.approvalRevision !== undefined) context.push(['Approval revision', metadata.approvalRevision]);

  return <div className="audit-detail">
    <AuditFields fields={fields}/>
    <h3>Event metadata</h3>
    {context.length > 0 ? <AuditFields fields={context}/> : <p>No additional metadata recorded.</p>}
  </div>;
}

function AuditFields({ fields }: { fields: [string, string | number][] }) {
  return <dl>{fields.map(([term, value]) => <div key={term}><dt>{term}</dt><dd>{value}</dd></div>)}</dl>;
}
