import { useEffect, useRef, useState } from 'react';
import { ApiError, label, request, write } from './api';
import { Link, Notice, useDateTime, useLoad } from './ui';
import type { Scope } from './ui';

const agents = [
  ['classification', 'Enquiry classification', 'Category, intent, urgency and suggested priority'],
  ['extraction', 'Enquiry details', 'Invoice references, amounts, dates and missing details'],
  ['retrieval', 'Policy lookup', 'Matching policies from this workspace'],
  ['routing', 'Department routing', 'Recommended department based on workspace routing rules'],
  ['response', 'Draft response', 'Customer reply drafted for human review'],
  ['validation', 'Response checks', 'Checks on source references, missing information and unsupported claims'],
] as const;

export function workflowStepName(id: string) {
  return agents.find(([key]) => key === id)?.[1] ?? label(id);
}

export type Result = {
  provider: 'mock' | 'llm';
  classification: { category: string; intent: string; urgency: string; priority: string };
  extraction: { customerName: string; customerEmail: string; invoices: string[]; amounts: { display: string }[];
    dates: string[]; entities: string[]; missing: string[] };
  retrieval: { sources: { id: string; title: string; excerpt: string }[] };
  routing: { department: string | null; reason: string };
  response: { subject: string; body: string; citations: string[] } | null;
  validation: { outcome: string; checks: string[]; missing: string[] };
};

type Run = { id: string; enquiryId: string; subject: string; state: string; attempts: number;
  durationMs: number | null; errorCode: string | null; createdAt: string; result: Result | null };
type Step = { agent: string; status: string; attempt: number; durationMs: number; errorCode: string | null; output: unknown };
type Execution = { run: Run; steps: Step[] };

function active(state: string) { return state === 'QUEUED' || state === 'RUNNING'; }

function useExecution(path: string | undefined, completed?: () => void, initiallyActive = false) {
  const [snapshot, setSnapshot] = useState<{ path: string; data?: Execution; error?: string }>();
  const [retry, setRetry] = useState(0);
  const callback = useRef(completed);
  useEffect(() => { callback.current = completed; }, [completed]);
  useEffect(() => {
    if (!path) return;
    const controller = new AbortController();
    let timer: number | undefined;
    let seenActive = initiallyActive;
    async function tick(url: string) {
      try {
        const data: Execution = await (await request(url, { signal: controller.signal })).json();
        if (controller.signal.aborted) return;
        setSnapshot({ path: url, data });
        if (active(data.run.state)) {
          seenActive = true;
          timer = window.setTimeout(() => void tick(url), 1200);
        } else if (seenActive) callback.current?.();
      } catch (failure) {
        if (controller.signal.aborted) return;
        if (failure instanceof ApiError && failure.status === 401) window.location.replace('/#signin');
        else setSnapshot({ path: url, error: failure instanceof Error ? failure.message : 'Unable to load workflow.' });
      }
    }
    void tick(path);
    return () => { controller.abort(); window.clearTimeout(timer); };
  }, [path, retry, initiallyActive]);
  return { data: snapshot?.path === path ? snapshot?.data : undefined,
    error: snapshot?.path === path ? snapshot?.error : undefined, refresh: () => setRetry(value => value + 1) };
}

export function WorkflowResult({ result }: { result: Result }) {
  const { classification, extraction, retrieval, routing, response, validation } = result;
  const facts = [
    ['Category', label(classification.category)], ['Intent', classification.intent],
    ['Urgency', label(classification.urgency)], ['Suggested priority', label(classification.priority)],
    ['Customer', extraction.customerName], ['Customer email', extraction.customerEmail],
    ['Invoices', extraction.invoices.join(', ')], ['Amounts', extraction.amounts.map(item => item.display).join(', ')],
    ['Dates', extraction.dates.join(', ')], ['Entities', extraction.entities.join(', ')],
    ['Recommended department', routing.department ?? 'Manual routing'],
  ];
  return <div className="ws-ai-output">
    <div className="ws-ai-result-heading"><h3>Workflow results</h3>
      <span className="ws-chip">{result.provider === 'mock' ? 'Simulated recommendations' : response ? 'AI-generated draft' : 'No draft generated'}</span></div>
    <dl className="ws-definition ws-ai-facts">{facts.map(([name, value]) => <div key={name}><dt>{name}</dt>
      <dd>{value || 'Not present'}</dd></div>)}</dl>
    <p>The suggested priority is advisory. The enquiry retains its assigned priority.</p>
    <section><h3>Supporting policies</h3>
      {!retrieval.sources.length && <p>No matching workspace policy was found.</p>}
      {retrieval.sources.map(source => <details key={source.id}><summary>{source.title}</summary>
        <p>{source.excerpt}</p><small>Reference {source.id}</small></details>)}
    </section>
    {response && <section className="ws-ai-draft"><h3>Suggested Response</h3><strong>{response.subject}</strong>
      <p className="ws-message">{response.body}</p><small>{response.citations.length} {response.citations.length === 1 ? 'source reference' : 'source references'} · Human review required</small></section>}
    <section><h3>Response checks</h3><p><strong>{label(validation.outcome)}</strong></p>
      <ul>{validation.checks.map(check => <li key={check}>{check}</li>)}</ul>
      {validation.missing.length > 0 && <p>Missing information: {validation.missing.join(', ')}</p>}
    </section>
  </div>;
}

function ExecutionView({ execution }: { execution: Execution }) {
  const { run, steps } = execution;
  const attempts = Array.from(new Set(steps.map(step => step.attempt)));
  return <>
    <p className="ws-ai-run-status" role="status"><strong>{label(run.state)}</strong> · {run.attempts} {run.attempts === 1 ? 'attempt' : 'attempts'}
      {run.durationMs != null && ' · ' + (run.durationMs / 1000).toFixed(2) + ' s'}</p>
    {run.errorCode && <Notice error>{label(run.errorCode)}{run.state === 'QUEUED' ? '. Retry queued.' : '.'}</Notice>}
    <ul className="ws-agents">{agents.map(([id, name]) => {
      const step = steps.find(item => item.attempt === run.attempts && item.agent === id);
      return <li key={id}><strong>{name}</strong><span className="ws-chip">{label(step?.status ?? 'WAITING')}</span>
        {step && step.status !== 'RUNNING' && <small>{step.durationMs} ms</small>}</li>;
    })}</ul>
    {attempts.length > 0 && <details className="ws-ai-attempts"><summary>Workflow step history</summary>
      {attempts.map(attempt => <section key={attempt}><h3>Attempt {attempt}</h3><ul>
        {steps.filter(step => step.attempt === attempt).map(step => <li key={step.agent}>
          {workflowStepName(step.agent)} · {label(step.status)} · {step.durationMs} ms
          {step.errorCode && ' · ' + label(step.errorCode)}
          {step.output != null && <details><summary>Step details</summary>
            <pre>{JSON.stringify(step.output, null, 2)}</pre></details>}
        </li>)}</ul></section>)}</details>}
    {run.result && <WorkflowResult result={run.result}/>}
  </>;
}

export function EnquiryWorkflow({ scope, enquiryId, status, onComplete }: {
  scope: Scope; enquiryId: string; status: string; onComplete: () => void;
}) {
  const collection = scope.api + '/enquiries/' + enquiryId + '/runs';
  const history = useLoad<Run[]>(collection);
  const [selected, setSelected] = useState<Run>();
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState('');
  const key = useRef<string | null>(null);
  const latest = selected ?? history.data?.[0];
  const execution = useExecution(latest ? scope.api + '/runs/' + latest.id : undefined,
    () => { history.retry(); onComplete(); }, latest ? active(latest.state) : false);
  const run = execution.data?.run ?? latest;
  const canStart = scope.operator && history.data && !history.error && !execution.error &&
    status !== 'RESOLVED' && (!run || run.state === 'FAILED');

  async function start() {
    setBusy(true);
    setFailure('');
    key.current ??= crypto.randomUUID();
    try {
      const result: Execution = await (await write(collection, 'POST', undefined, key.current)).json();
      setSelected(result.run);
      key.current = null;
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) window.location.replace('/#signin');
      else setFailure(error instanceof Error ? error.message : 'Workflow could not be queued.');
    } finally { setBusy(false); }
  }

  return <section className="ws-panel" aria-label="Enquiry workflow">
    <header className="ws-panel-header"><div><h2>Enquiry workflow</h2><p>Review suggested routing and a draft response before approval.</p></div>
      {scope.operator && <button className="ws-button" disabled={busy || !canStart} onClick={() => void start()}>
        {busy ? 'Queuing…' : run?.state === 'FAILED' ? 'Retry workflow' : 'Start workflow'}</button>}</header>
    {failure && <Notice error>{failure}</Notice>}
    {history.error ? <Notice error retry={history.retry}>{history.error}</Notice> :
      execution.error ? <Notice error retry={execution.refresh}>{execution.error}</Notice> :
      execution.data ? <ExecutionView execution={execution.data}/> :
      !history.data || latest ? <Notice>Loading workflow…</Notice> : <Notice>No workflow has run for this enquiry.</Notice>}
  </section>;
}

export function WorkflowDirectory({ scope, showAgents }: { scope: Scope; showAgents: boolean }) {
  const dateTime = useDateTime();
  const runs = useLoad<Run[]>(scope.api + '/runs');
  const [selected, select] = useState<string>();
  const id = selected ?? (showAgents ? runs.data?.[0]?.id : undefined);
  const execution = useExecution(id ? scope.api + '/runs/' + id : undefined, runs.retry);
  return <div className="ws-detail">
    {showAgents && <section className="ws-panel"><header className="ws-panel-header"><h2>Assistant responsibilities</h2></header>
      <ul className="ws-agents ws-agent-directory">{agents.map(([id, title, description]) =>
        <li key={id}><strong>{title}</strong><p>{description}</p></li>)}</ul></section>}
    <section className="ws-panel"><header className="ws-panel-header"><h2>{showAgents ? 'Recent workflow runs' : 'Workflow runs'}</h2>
      <button className="ws-button ws-outline" onClick={runs.retry}>Refresh</button></header>
      {runs.error ? <Notice error retry={runs.retry}>{runs.error}</Notice> : !runs.data ? <Notice>Loading runs…</Notice> :
        runs.data.length ? <div className="ws-table-wrap"><table className="ws-table"><thead><tr>
          <th scope="col">Enquiry</th><th scope="col">Status</th><th scope="col">Created</th><th scope="col">Attempts</th>
          <th scope="col">Execution</th></tr></thead><tbody>{runs.data.map(run => <tr key={run.id}>
          <td><Link to={scope.root + '/enquiries/' + run.enquiryId} navigate={scope.navigate}>{run.subject}</Link></td>
          <td>{label(run.id === id ? execution.data?.run.state ?? run.state : run.state)}</td>
          <td>{dateTime(run.createdAt)}</td><td>{run.attempts}</td><td><button className="ws-button ws-outline"
            aria-pressed={id === run.id} onClick={() => select(run.id)}>View run</button></td></tr>)}</tbody></table></div>
          : <Notice>No workflow executions in this workspace yet.</Notice>}
    </section>
    {id && <section className="ws-panel"><header className="ws-panel-header"><h2>Execution detail</h2></header>
      {execution.error ? <Notice error retry={execution.refresh}>{execution.error}</Notice> :
        execution.data ? <ExecutionView execution={execution.data}/> : <Notice>Loading execution…</Notice>}
    </section>}
  </div>;
}
