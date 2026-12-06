import { useState } from 'react';
import type { FormEvent } from 'react';
import { ApiError, categories, label, priorities, sources, statuses, write } from './api';
import type { Detail, Overview, Page, Summary } from './api';
import { Link, Notice, useDateTime, useLoad } from './ui';
import type { Scope } from './ui';
import { EnquiryWorkflow } from './AIWorkflow';

function Status({ value }: { value: string }) {
  return <span className={'ws-chip ws-status-' + value.toLowerCase()}>{label(value)}</span>;
}

function EnquiryTable({ rows, scope }: { rows: Summary[]; scope: Scope }) {
  const dateTime = useDateTime();
  return <div className="ws-table-wrap" tabIndex={0} role="region" aria-label="Enquiry results">
    <table className="ws-table">
      <thead><tr><th scope="col">Enquiry</th><th scope="col">Status</th><th scope="col">Category</th>
        <th scope="col">Priority</th><th scope="col">Department</th><th scope="col">Created</th></tr></thead>
      <tbody>{rows.map(item => <tr key={item.id}>
        <td><Link to={scope.root + '/enquiries/' + item.id} navigate={scope.navigate}>{item.subject}</Link>
          <small>{item.customerName}{item.synthetic && <span className="ws-sample">Synthetic demo</span>}</small></td>
        <td><Status value={item.status}/></td><td>{label(item.category)}</td><td>{label(item.priority)}</td>
        <td>{item.department ?? 'Unassigned'}</td><td><time dateTime={item.createdAt}>{dateTime(item.createdAt)}</time></td>
      </tr>)}</tbody>
    </table>
  </div>;
}

export function OverviewView({ scope }: { scope: Scope }) {
  const { data, error, retry } = useLoad<Overview>(scope.api + '/overview');
  if (error) return <Notice error retry={retry}>{error}</Notice>;
  if (!data) return <Notice>Loading workspace overview…</Notice>;
  const maxDay = Math.max(1, ...data.activity.map(day => day.count));
  const metrics = [
    { name: 'Total enquiries', count: data.total, icon: '▤' },
    ...statuses.map((status, index) => ({ name: label(status), count: data.statuses[status] ?? 0, icon: ['◷', '↻', '◇', '✓', '◉'][index] })),
  ];
  const fmt = new Intl.DateTimeFormat(undefined, { month: 'short', day: 'numeric', timeZone: 'UTC' });
  return <>
    <section className="ws-metrics" aria-label="Enquiry statistics">
      {metrics.map(item => <article className="ws-metric" key={item.name}><span aria-hidden="true">{item.icon}</span>
        <h2>{item.name}</h2><strong>{item.count.toLocaleString()}</strong></article>)}
    </section>
    <div className="ws-insights">
      <section className="ws-panel ws-insight"><header><h2>Enquiry activity</h2><p>New enquiries by day · Last 7 days, UTC</p></header>
        <ol className="ws-chart" aria-label="Daily enquiry counts">
          {data.activity.map(day => <li key={day.date}><strong>{day.count}</strong>
            <div className="ws-bar-track" aria-hidden="true"><span style={{ height: (day.count / maxDay * 100) + '%' }}/></div>
            <time dateTime={day.date}>{fmt.format(new Date(day.date + 'T00:00:00Z'))}</time></li>)}
        </ol>
      </section>
      <section className="ws-panel ws-insight"><header><h2>Category distribution</h2><p>All enquiries in this workspace</p></header>
        {data.total === 0 ? <p>No categories to display yet.</p> : <ul className="ws-distribution">
          {categories.filter(category => data.categories[category]).map(category => <li key={category}>
            <div><span>{label(category)}</span><strong>{data.categories[category]}</strong></div>
            <span className="ws-progress" aria-hidden="true"><i style={{ width: (data.categories[category] / data.total * 100) + '%' }}/></span>
          </li>)}</ul>}
      </section>
    </div>
    <section className="ws-panel">
      <header className="ws-panel-header"><h2>Recent enquiries</h2><Link to={scope.root + '/enquiries'} navigate={scope.navigate}>View customer enquiries</Link></header>
      {data.recent.length ? <EnquiryTable rows={data.recent} scope={scope}/> : <Notice>No enquiries yet.</Notice>}
    </section>
  </>;
}

function Filter({ name, values }: { name: string; values: string[] }) {
  return <label>{name}<select name={name.toLowerCase()}><option value="">All</option>
    {values.map(value => <option value={value} key={value}>{label(value)}</option>)}</select></label>;
}

export function EnquiryInbox({ scope }: { scope: Scope }) {
  const [filters, setFilters] = useState('');
  const [page, setPage] = useState(1);
  const { data, error, retry } = useLoad<Page>(scope.api + '/enquiries?page=' + page + filters);
  const pageCount = data ? Math.max(1, Math.ceil(data.total / data.size)) : 1;
  return <section className="ws-panel">
    <form className="ws-filters" onSubmit={event => {
      event.preventDefault();
      const form = new FormData(event.currentTarget);
      const query = new URLSearchParams();
      for (const key of ['q', 'status', 'category', 'priority', 'source']) {
        const value = String(form.get(key) ?? '').trim();
        if (value) query.set(key, value);
      }
      setPage(1);
      setFilters(query.size ? '&' + query.toString() : '');
    }} onReset={() => { setPage(1); setFilters(''); }}>
      <label className="ws-search">Search<input type="search" name="q" placeholder="Subject, customer or email" maxLength={120}/></label>
      <Filter name="Status" values={statuses}/><Filter name="Category" values={categories}/>
      <Filter name="Priority" values={priorities}/><Filter name="Source" values={sources}/>
      <div className="ws-filter-actions"><button type="submit" className="ws-button">Apply filters</button>
        <button type="reset" className="ws-button ws-outline">Reset</button></div>
    </form>
    {error ? <Notice error retry={retry}>{error}</Notice> : !data ? <Notice>Loading enquiries…</Notice> :
      data.items.length ? <EnquiryTable rows={data.items} scope={scope}/> : <Notice>No enquiries match these filters.</Notice>}
    {data && <footer className="ws-pager">
      <p>{data.total} {data.total === 1 ? 'enquiry' : 'enquiries'} · Page {page} of {pageCount}</p>
      <div><button className="ws-button ws-outline" disabled={page <= 1} onClick={() => setPage(page - 1)}>Previous</button>
      <button className="ws-button ws-outline" disabled={page >= pageCount} onClick={() => setPage(page + 1)}>Next</button></div>
    </footer>}
  </section>;
}

const fields = [
  { name: 'source', title: 'Source channel', values: sources, defaultValue: 'EMAIL' },
  { name: 'category', title: 'Category', values: categories, defaultValue: 'GENERAL' },
  { name: 'priority', title: 'Priority', values: priorities, defaultValue: 'NORMAL' },
];

export function EnquiryForm({ scope }: { scope: Scope }) {
  const { data, error, retry } = useLoad<{ id: string; name: string }[]>(scope.api + '/departments');
  const [busy, setBusy] = useState(false);
  const [saveError, setSaveError] = useState('');
  const [draft, setDraft] = useState<{ key: string; payload: string }>();
  const back = scope.root + '/enquiries';
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const entries = Object.fromEntries(new FormData(event.currentTarget).entries());
    const body = { ...entries, departmentId: entries.departmentId || null };
    const payload = JSON.stringify(body);
    const key = draft?.payload === payload ? draft.key : crypto.randomUUID();
    setDraft({ key, payload });
    setSaveError('');
    setBusy(true);
    try {
      const response: Detail = await (await write(scope.api + '/enquiries', 'POST', body, key)).json();
      if (window.location.pathname === back + '/new') {
        scope.navigate(back + '/' + response.enquiry.id, true);
      }
    } catch (failure) {
      if (failure instanceof ApiError && failure.status === 401) window.location.replace('/#signin');
      else setSaveError(failure instanceof Error ? failure.message : 'The enquiry could not be saved.');
    } finally { setBusy(false); }
  }
  if (error) return <Notice error retry={retry}>{error}</Notice>;
  if (!data) return <Notice>Loading enquiry form…</Notice>;
  return <form className="ws-panel ws-form" onSubmit={submit}>
    <div className="ws-form-grid">
      <label>Customer name<input name="customerName" required maxLength={120} autoComplete="off"/></label>
      <label>Customer email<input name="customerEmail" type="email" required maxLength={254} autoComplete="off"/></label>
      <label className="ws-full">Subject<input name="subject" required maxLength={180}/></label>
      <label className="ws-full">Message<textarea name="message" rows={7} required maxLength={10000}/></label>
      {fields.map(field => <label key={field.name}>{field.title}<select name={field.name} defaultValue={field.defaultValue}>
        {field.values.map(value => <option value={value} key={value}>{label(value)}</option>)}</select></label>)}
      <label>Assigned department<select name="departmentId"><option value="">Unassigned</option>
        {data.map(department => <option key={department.id} value={department.id}>{department.name}</option>)}</select></label>
    </div>
    {saveError && <Notice error>{saveError}</Notice>}
    <div className="ws-form-actions"><button className="ws-button" disabled={busy}>{busy ? 'Saving…' : 'Create enquiry'}</button>
      <Link className="ws-button ws-outline" to={back} navigate={scope.navigate}>Cancel</Link></div>
  </form>;
}

export function EnquiryDetail({ id, scope }: { id: string; scope: Scope }) {
  const dateTime = useDateTime();
  const path = scope.api + '/enquiries/' + encodeURIComponent(id);
  const { data, error, retry } = useLoad<Detail>(path);
  const [next, setNext] = useState('');
  const [busy, setBusy] = useState(false);
  const [feedback, setFeedback] = useState<{ text: string; error?: boolean }>();
  if (error) return <Notice error retry={retry}>{error}</Notice>;
  if (!data) return <Notice>Loading enquiry…</Notice>;
  const detail = data;
  const item = detail.enquiry;
  async function update(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setBusy(true);
    setFeedback(undefined);
    try {
      await write(path + '/status', 'PATCH', { status: next, version: detail.version });
      setNext('');
      setFeedback({ text: 'Enquiry status updated.' });
      retry();
    } catch (failure) {
      if (failure instanceof ApiError && failure.status === 401) window.location.replace('/#signin');
      else {
        setFeedback({ text: failure instanceof Error ? failure.message : 'The status could not be updated.', error: true });
        if (failure instanceof ApiError && failure.status === 409) { setNext(''); retry(); }
      }
    } finally { setBusy(false); }
  }
  return <div className="ws-detail">
    <Link to={scope.root + '/enquiries'} navigate={scope.navigate}>Back to customer enquiries</Link>
    <div className="ws-detail-grid">
      <section className="ws-panel ws-case">
        <header><Status value={item.status}/>{item.synthetic && <span className="ws-sample">Synthetic demo</span>}<h2>{item.subject}</h2></header>
        <p className="ws-message">{detail.message}</p>
        {detail.approvalId && <Link className="ws-button ws-outline" to={scope.root + '/approvals/' + detail.approvalId}
          navigate={scope.navigate}>Open approval</Link>}
        {scope.operator && detail.allowedStatuses.length > 0 && <form className="ws-status-form" onSubmit={update}>
          <label>Change status<select value={next} onChange={event => setNext(event.target.value)} required>
            <option value="">Select status</option>
            {detail.allowedStatuses.map(status => <option key={status} value={status}>{label(status)}</option>)}
          </select></label><button className="ws-button" disabled={!next || busy}>{busy ? 'Saving…' : 'Update status'}</button>
        </form>}
        {feedback && <Notice error={feedback.error}>{feedback.text}</Notice>}
      </section>
      <section className="ws-panel ws-case"><h2>Enquiry information</h2>
        <dl className="ws-definition">
          {[
            ['Customer', item.customerName], ['Email', detail.customerEmail], ['Source', label(item.source)],
            ['Category', label(item.category)], ['Assigned priority', label(item.priority)],
            ['Department', item.department ?? 'Unassigned'], ['Created', dateTime(item.createdAt)], ['Updated', dateTime(item.updatedAt)],
          ].map(([key, value]) => <div key={key}><dt>{key}</dt><dd>{value}</dd></div>)}
        </dl>
      </section>
    </div>
    <EnquiryWorkflow scope={scope} enquiryId={id} status={item.status} onComplete={retry}/>
    <section className="ws-panel"><header className="ws-panel-header"><h2>Activity history</h2></header>
      {detail.activity.length ? <ul className="ws-events">{detail.activity.map(event => <li key={event.id}>
        <div><strong>{label(event.event)}</strong>
          <p>{event.previousStatus ? label(event.previousStatus) + ' → ' : ''}{label(event.nextStatus)}</p></div>
        <time dateTime={event.occurredAt}>{dateTime(event.occurredAt)}</time>
      </li>)}</ul> : <Notice>No activity recorded yet.</Notice>}
    </section>
  </div>;
}
