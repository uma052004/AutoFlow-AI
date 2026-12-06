import { useState } from 'react';
import type { FormEvent } from 'react';
import { ApiError, label, write } from './api';
import { WorkflowResult } from './AIWorkflow';
import type { Result } from './AIWorkflow';
import { Link, Notice, useDateTime, useLoad } from './ui';
import type { Scope } from './ui';

const states = ['PENDING', 'APPROVED', 'REJECTED', 'REVISION_REQUESTED'] as const;
const decisions = [
  ['APPROVE', 'Approve'], ['REJECT', 'Reject'], ['REQUEST_REVISION', 'Request revision'],
] as const;
type Decision = typeof decisions[number][0];
type Summary = {
  id: string; enquiryId: string; subject: string; customerName: string;
  state: typeof states[number]; revision: number; updatedAt: string; decidedAt: string | null;
};
type Detail = {
  id: string; enquiryId: string; state: Summary['state']; revision: number; version: number;
  viewerId: string; decidedAt: string | null;
  enquiry: { subject: string; message: string; customerName: string; customerEmail: string; status: string };
  workflow: Result;
  drafts: { revision: number; authorId: string; author: string; recipient: string; subject: string; body: string; createdAt: string }[];
  history: { id: string; revision: number; actor: string; action: string; comment: string | null; occurredAt: string }[];
};

function Badge({ value }: { value: string }) {
  return <span className={'ws-chip ws-review-' + value.toLowerCase()}>{label(value)}</span>;
}

export function ApprovalQueue({ scope }: { scope: Scope }) {
  const dateTime = useDateTime();
  const [state, setState] = useState<Summary['state']>('PENDING');
  const list = useLoad<Summary[]>(scope.api + '/approvals?state=' + state);
  return <section className="ws-panel" aria-label="Approval queue">
    <header className="ws-panel-header"><div><h2>Review queue</h2><p>Review the exact draft and its evidence before recording a decision.</p></div></header>
    <div className="ws-review-tabs" role="group" aria-label="Filter by approval status">
      {states.map(value => <button type="button" key={value} className="ws-button ws-outline"
        aria-pressed={value === state} onClick={() => setState(value)}>{label(value)}</button>)}
    </div>
    {list.error ? <Notice error retry={list.retry}>{list.error}</Notice> :
      !list.data ? <Notice>Loading approvals…</Notice> :
      !list.data.length ? <Notice>No {label(state).toLowerCase()} reviews in this workspace.</Notice> :
      <div className="ws-table-wrap" tabIndex={0} role="region" aria-label="Approval results">
        <table className="ws-table">
          <thead><tr>{['Enquiry', 'Customer', 'Status', 'Revision', 'Updated'].map(name =>
            <th key={name} scope="col">{name}</th>)}</tr></thead>
          <tbody>{list.data.map(item => <tr key={item.id}>
            <td><Link to={scope.root + '/approvals/' + item.id} navigate={scope.navigate}>{item.subject}</Link></td>
            <td>{item.customerName}</td><td><Badge value={item.state}/></td><td>{item.revision}</td>
            <td><time dateTime={item.updatedAt}>{dateTime(item.updatedAt)}</time></td>
          </tr>)}</tbody>
        </table>
      </div>}
  </section>;
}

export function ApprovalDetail({ scope, id }: { scope: Scope; id: string }) {
  const dateTime = useDateTime();
  const path = scope.api + '/approvals/' + encodeURIComponent(id);
  const load = useLoad<Detail>(path);
  const [selection, setSelection] = useState<Decision | 'EDIT'>();
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<{ text: string; error?: boolean }>();
  if (load.error) return <Notice error retry={load.retry}>{load.error}</Notice>;
  if (!load.data) return <Notice>Loading review…</Notice>;
  const item = load.data;
  const draft = item.drafts[0];
  const editable = scope.operator && ['PENDING', 'REVISION_REQUESTED'].includes(item.state);
  const reviewable = scope.approver && item.state === 'PENDING' && item.viewerId !== draft.authorId;

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!selection) return;
    const form = new FormData(event.currentTarget);
    const payload = { version: item.version, revision: item.revision, comment: String(form.get('comment') ?? '') };
    setBusy(true);
    setNotice(undefined);
    try {
      if (selection === 'EDIT') {
        await write(path + '/draft', 'PATCH', {
          ...payload, subject: String(form.get('subject')), body: String(form.get('body')),
        });
      } else {
        await write(path + '/decisions', 'POST', { ...payload, decision: selection });
      }
      setSelection(undefined);
      setNotice({ text: selection === 'EDIT' ? 'New draft revision submitted for review.' : 'Review decision recorded.' });
      load.retry();
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) window.location.replace('/#signin');
      else {
        setNotice({ error: true, text: error instanceof Error ? error.message : 'The review could not be saved.' });
        if (error instanceof ApiError && error.status === 409) {
          setSelection(undefined);
          load.retry();
        }
      }
    } finally { setBusy(false); }
  }

  return <div className="ws-detail">
    <Link to={scope.root + '/approvals'} navigate={scope.navigate}>Back to approvals</Link>
    {notice && <Notice error={notice.error}>{notice.text}</Notice>}
    <div className="ws-detail-grid ws-review-grid">
      <section className="ws-panel ws-case" aria-label="Current draft">
        <header><Badge value={item.state}/><h2>Draft revision {item.revision}</h2></header>
        <dl className="ws-definition">
          <div><dt>Recipient</dt><dd>{draft.recipient}</dd></div>
          <div><dt>Subject</dt><dd>{draft.subject}</dd></div>
          <div><dt>Draft author</dt><dd>{draft.author || 'Workspace member'}</dd></div>
          {item.decidedAt && <div><dt>Decision time</dt><dd><time dateTime={item.decidedAt}>{dateTime(item.decidedAt)}</time></dd></div>}
        </dl>
        <p className="ws-message">{draft.body}</p>
        <div className="ws-review-actions">
          {editable && <button type="button" className="ws-button ws-outline" disabled={busy} onClick={() => setSelection('EDIT')}>Edit draft</button>}
          {reviewable && decisions.map(([key, text]) => <button key={key} type="button" disabled={busy}
            className={'ws-button' + (key === 'APPROVE' ? '' : ' ws-outline')} onClick={() => setSelection(key)}>{text}</button>)}
        </div>
        {scope.approver && item.state === 'PENDING' && item.viewerId === draft.authorId &&
          <p>A different reviewer must decide this revision.</p>}
        {selection && <form key={selection} className="ws-review-form" onSubmit={save}>
          {selection === 'EDIT' ? <>
            <label>Subject<input name="subject" defaultValue={draft.subject} maxLength={180} required/></label>
            <label>Draft body<textarea name="body" defaultValue={draft.body} rows={8} maxLength={2500} required/></label>
          </> : <strong>{decisions.find(([key]) => key === selection)?.[1]} revision {item.revision}?</strong>}
          <label>{selection === 'EDIT' ? 'Edit notes' : 'Reviewer comment'}<textarea name="comment" rows={3} maxLength={1000}
            required={selection === 'REJECT' || selection === 'REQUEST_REVISION'}/></label>
          <div className="ws-review-actions">
            <button type="submit" className="ws-button" disabled={busy}>{busy ? 'Saving…' : selection === 'EDIT' ? 'Save revision' : 'Confirm decision'}</button>
            <button type="button" className="ws-button ws-outline" disabled={busy} onClick={() => setSelection(undefined)}>Cancel</button>
          </div>
        </form>}
      </section>
      <section className="ws-panel ws-case" aria-label="Original enquiry">
        <header><h2>Original enquiry</h2></header>
        <dl className="ws-definition">
          <div><dt>Customer</dt><dd>{item.enquiry.customerName}</dd></div>
          <div><dt>Email</dt><dd>{item.enquiry.customerEmail}</dd></div>
          <div><dt>Subject</dt><dd>{item.enquiry.subject}</dd></div>
          <div><dt>Case status</dt><dd>{label(item.enquiry.status)}</dd></div>
        </dl>
        <p className="ws-message">{item.enquiry.message}</p>
        <Link className="ws-button ws-outline" to={scope.root + '/enquiries/' + item.enquiryId} navigate={scope.navigate}>Open enquiry</Link>
      </section>
    </div>
    <section className="ws-panel"><header className="ws-panel-header"><h2>Supporting evidence and suggested response</h2></header>
      <WorkflowResult result={item.workflow}/></section>
    <section className="ws-panel"><header className="ws-panel-header"><h2>Approval history</h2></header>
      <ul className="ws-events">{item.history.map(event => <li key={event.id}>
        <div><strong>{label(event.action)} · Revision {event.revision}</strong><p>{event.actor}</p>
          {event.comment && <p className="ws-message">{event.comment}</p>}</div>
        <time dateTime={event.occurredAt}>{dateTime(event.occurredAt)}</time>
      </li>)}</ul>
    </section>
    {item.drafts.length > 1 && <section className="ws-panel ws-case"><h2>Earlier draft revisions</h2>
      {item.drafts.slice(1).map(previous => <details className="ws-review-previous" key={previous.revision}>
        <summary>Revision {previous.revision} · {dateTime(previous.createdAt)}</summary>
        <strong>{previous.subject}</strong><p className="ws-message">{previous.body}</p>
      </details>)}
    </section>}
  </div>;
}
