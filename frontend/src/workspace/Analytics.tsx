import { useRef, useState } from 'react';
import type { FormEvent, KeyboardEvent, Ref } from 'react';
import { label } from './api';
import { workflowStepName } from './AIWorkflow';
import { Notice, useLoad } from './ui';
import type { Scope } from './ui';
import './analytics.css';

type Range = { startDate: string; endDate: string };
type Average = { averageMs: number | null; sampleCount: number };
type Rate = { fraction: number | null; sampleCount: number };
type Counts = Record<string, number>;
type Day = { date: string; count: number };
type Agent = {
  agent: string; succeeded: number; failed: number; skipped: number; running: number;
  successRate: Rate; successfulDuration: Average;
};
type Approvals = {
  created: number; createdByState: Counts; decisions: number; decisionsByAction: Counts; reviewDuration: Average;
};
type Dashboard = {
  range: Range & { timezone: string };
  enquiries: {
    total: number; syntheticCount: number; byStatus: Counts; byCategory: Counts;
    dailyIntake: Day[]; firstResolution: Average;
  };
  workflow: {
    created: number; createdByState: Counts; succeeded: number; failed: number;
    successRate: Rate; processing: Average; initialQueueWait: Average;
  };
  agents: Agent[];
  approvals: Approvals;
};

const integer = new Intl.NumberFormat();
const decimal = new Intl.NumberFormat(undefined, { maximumFractionDigits: 1 });
const percent = new Intl.NumberFormat(undefined, { style: 'percent', maximumFractionDigits: 1 });
const dateFormat = new Intl.DateTimeFormat(undefined, { timeZone: 'UTC', month: 'short', day: 'numeric', year: 'numeric' });
const dayMs = 86_400_000;
const missing = 'Not available';

function utcDate(value: string) {
  return dateFormat.format(new Date(value + 'T00:00:00Z'));
}

function defaultRange(): Range {
  const now = Date.now();
  return { startDate: new Date(now - 29 * dayMs).toISOString().slice(0, 10), endDate: new Date(now).toISOString().slice(0, 10) };
}

function average(value: Average) {
  const ms = value.averageMs;
  if (ms === null) return missing;
  const [divisor, unit]: [number, string] = ms >= dayMs ? [dayMs, 'd'] : ms >= 3_600_000 ? [3_600_000, 'h']
    : ms >= 60_000 ? [60_000, 'min'] : ms >= 1000 ? [1000, 's'] : [1, 'ms'];
  return decimal.format(ms / divisor) + ' ' + unit;
}

function rate(value: Rate) {
  return value.fraction === null ? missing : percent.format(value.fraction);
}

function samples(count: number, unit: string, plural = unit + 's') {
  return integer.format(count) + ' ' + (count === 1 ? unit : plural);
}

export function AnalyticsView({ scope }: { scope: Scope }) {
  const [range, setRange] = useState(defaultRange);
  const filter = useRef<HTMLFormElement>(null);
  const query = new URLSearchParams(range);
  const { data, error, retry } = useLoad<Dashboard>(scope.api + '/analytics/dashboard?' + query);
  return <div className="analytics">
    <AnalyticsDateRange initial={range} apply={setRange} formRef={filter}/>
    {error ? <Notice error retry={() => {
      filter.current?.querySelector('button')?.focus();
      retry();
    }}>{error}</Notice> : data
      ? <AnalyticsResults key={data.range.startDate + data.range.endDate} report={data}/>
      : <Notice>Loading reports…</Notice>}
  </div>;
}

function AnalyticsDateRange({ initial, apply, formRef }: {
  initial: Range; apply: (range: Range) => void; formRef: Ref<HTMLFormElement>;
}) {
  const [error, setError] = useState('');
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const values = new FormData(event.currentTarget);
    const startDate = String(values.get('startDate'));
    const endDate = String(values.get('endDate'));
    const days = (Date.parse(endDate) - Date.parse(startDate)) / dayMs + 1;
    if (days < 1 || days > 366 || !Number.isFinite(days)) {
      setError('Choose a UTC date range of 1 to 366 days.');
      return;
    }
    setError('');
    apply({ startDate, endDate });
  }
  return <section className="ws-panel analytics-filter">
    <form ref={formRef} className="ws-panel-header" onSubmit={submit}>
      <div><h2>Reporting period</h2><p>Dates are inclusive and use UTC.</p></div>
      <div className="analytics-filter-fields">
        <label>Start date<input type="date" name="startDate" required defaultValue={initial.startDate}
          min="0001-01-01" max="9999-12-31"/></label>
        <label>End date<input type="date" name="endDate" required defaultValue={initial.endDate}
          min="0001-01-01" max="9999-12-31"/></label>
        <button className="ws-button" type="submit">Apply dates</button>
      </div>
    </form>
    {error && <Notice error>{error}</Notice>}
  </section>;
}

function AnalyticsResults({ report }: { report: Dashboard }) {
  const { enquiries, workflow, agents, approvals, range } = report;
  const hasAgentActivity = agents.some(agent => agent.running || agent.succeeded || agent.failed || agent.skipped);
  const empty = !enquiries.total && !enquiries.firstResolution.sampleCount && !workflow.created
    && !workflow.successRate.sampleCount && !hasAgentActivity && !approvals.created && !approvals.decisions;
  return <>
    <p className="analytics-period" role="status">Showing {utcDate(range.startDate)} – {utcDate(range.endDate)}
      {enquiries.syntheticCount > 0 && <> · {samples(enquiries.syntheticCount, 'demo enquiry', 'demo enquiries')} in intake</>}</p>
    {empty && <Notice>No activity was recorded in this date range.</Notice>}
    <div className="analytics-kpis">
      <KpiCard title="Total enquiries" value={integer.format(enquiries.total)} note="Created in range"/>
      <KpiCard title="Workflow success" value={rate(workflow.successRate)}
        note={samples(workflow.successRate.sampleCount, 'completed run')}/>
      <KpiCard title="Avg. processing time" value={average(workflow.processing)}
        note={samples(workflow.processing.sampleCount, 'timed run')}/>
      <KpiCard title="Avg. first resolution" value={average(enquiries.firstResolution)}
        note={samples(enquiries.firstResolution.sampleCount, 'recorded resolution')}/>
      <KpiCard title="Approval decisions" value={integer.format(approvals.decisions)} note="Decisions on draft revisions"/>
    </div>
    <div className="analytics-intake">
      <DailyTrendChart days={enquiries.dailyIntake}/>
      <div className="analytics-stack">
        <StatusBreakdown title="Enquiry status" note="Current status of enquiries created in range." counts={enquiries.byStatus}/>
        <StatusBreakdown title="Enquiry categories" counts={enquiries.byCategory}/>
      </div>
    </div>
    <div className="analytics-operations">
      <section className="ws-panel analytics-card">
        <h2>Workflow execution</h2>
        <dl className="analytics-facts">
          <div><dt>Runs created</dt><dd>{integer.format(workflow.created)}</dd></div>
          <div><dt>Succeeded in range</dt><dd>{integer.format(workflow.succeeded)}</dd></div>
          <div><dt>Failed in range</dt><dd>{integer.format(workflow.failed)}</dd></div>
          <div><dt>Avg. initial queue wait</dt><dd>{average(workflow.initialQueueWait)}
            <small>{samples(workflow.initialQueueWait.sampleCount, 'timed run')}</small></dd></div>
        </dl>
        <StatusBreakdown title="Current state of runs created in range" counts={workflow.createdByState} nested/>
      </section>
      <ApprovalMetrics approvals={approvals}/>
    </div>
    <AgentPerformanceTable agents={agents}/>
  </>;
}

function KpiCard({ title, value, note }: { title: string; value: string; note: string }) {
  return <article className="ws-metric analytics-kpi"><h2>{title}</h2><strong>{value}</strong><p>{note}</p></article>;
}

function DailyTrendChart({ days }: { days: Day[] }) {
  const [page, setPage] = useState(0);
  const [active, setActive] = useState(0);
  const pageSize = 31;
  const visible = days.slice(page * pageSize, (page + 1) * pageSize);
  const maximum = Math.max(1, ...visible.map(day => day.count));
  const selected = visible[active];
  const lastPage = (page + 1) * pageSize >= days.length;
  function turn(next: number) {
    setPage(next);
    setActive(0);
  }
  function move(event: KeyboardEvent<HTMLButtonElement>, index: number) {
    const next = event.key === 'ArrowRight' ? Math.min(index + 1, visible.length - 1)
      : event.key === 'ArrowLeft' ? Math.max(index - 1, 0)
      : event.key === 'Home' ? 0 : event.key === 'End' ? visible.length - 1 : undefined;
    if (next === undefined) return;
    event.preventDefault();
    event.currentTarget.parentElement?.parentElement?.querySelectorAll('button')[next]?.focus();
  }
  return <section className="ws-panel analytics-card analytics-trend" aria-labelledby="analytics-trend-title">
    <header><h2 id="analytics-trend-title">Daily enquiry intake</h2><p>Enquiries created each UTC day.</p></header>
    <div className="analytics-trend-readout" role="status">{selected
      ? <><time dateTime={selected.date}>{utcDate(selected.date)}</time><strong>{integer.format(selected.count)}</strong></>
      : 'No daily observations'}</div>
    <ul className="analytics-bars" aria-label="Daily intake chart. Use the arrow keys to inspect days.">
      {visible.map((day, index) => <li key={day.date}><button type="button" tabIndex={index === active ? 0 : -1}
        aria-label={utcDate(day.date) + ', ' + integer.format(day.count) + ' enquiries'} aria-pressed={index === active}
        onFocus={() => setActive(index)} onClick={() => setActive(index)} onPointerEnter={event => {
          if (event.pointerType === 'mouse') setActive(index);
        }} onKeyDown={event => move(event, index)}>
        <span style={{ height: Math.max(2, day.count / maximum * 100) + '%' }} aria-hidden="true"/>
      </button></li>)}
    </ul>
    {visible.length > 0 && <div className="analytics-chart-axis">
      <span>{utcDate(visible[0].date)}</span><span>{utcDate(visible[visible.length - 1].date)}</span>
    </div>}
    {days.length > pageSize && <div className="analytics-chart-pages">
      <button type="button" className="ws-button ws-outline" aria-disabled={!page}
        onClick={() => { if (page) turn(page - 1); }}>Earlier</button>
      <button type="button" className="ws-button ws-outline" aria-disabled={lastPage}
        onClick={() => { if (!lastPage) turn(page + 1); }}>Later</button>
    </div>}
    <details className="analytics-chart-table"><summary>View daily data table</summary>
      <div className="analytics-daily-scroll" tabIndex={0} role="region" aria-label="Daily enquiry intake data">
        <table className="ws-table"><thead><tr><th scope="col">UTC date</th><th scope="col">Enquiries</th></tr></thead>
          <tbody>{days.map(day => <tr key={day.date}><th scope="row"><time dateTime={day.date}>{utcDate(day.date)}</time></th>
            <td>{integer.format(day.count)}</td></tr>)}</tbody></table>
      </div>
    </details>
  </section>;
}

function StatusBreakdown({ title, note, counts, nested }: {
  title: string; note?: string; counts: Counts; nested?: boolean;
}) {
  const entries = Object.entries(counts).sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]));
  const total = entries.reduce((amount, [, value]) => amount + value, 0);
  const Heading = nested ? 'h3' : 'h2';
  return <section className={nested ? 'analytics-breakdown' : 'ws-panel analytics-card analytics-breakdown'}>
    <Heading>{title}</Heading>
    {note && <p>{note}</p>}
    {total > 0 ? <table className="analytics-breakdown-table" aria-label={title}>
      <thead className="ws-sr"><tr><th scope="col">Group</th><th scope="col">Count</th></tr></thead>
      <tbody>{entries.map(([name, count]) => <tr key={name}>
        <th scope="row">{label(name)}<span className="ws-progress" aria-hidden="true">
          <i style={{ width: count / total * 100 + '%' }}/></span></th><td>{integer.format(count)}</td>
      </tr>)}</tbody>
    </table> : <p className="analytics-no-data">No records in range.</p>}
  </section>;
}

function ApprovalMetrics({ approvals }: { approvals: Approvals }) {
  return <section className="ws-panel analytics-card">
    <h2>Approvals</h2>
    <dl className="analytics-facts">
      <div><dt>Requests created</dt><dd>{integer.format(approvals.created)}</dd></div>
      <div><dt>Avg. draft review time</dt><dd>{average(approvals.reviewDuration)}
        <small>{samples(approvals.reviewDuration.sampleCount, 'timed decision')}</small></dd></div>
    </dl>
    <div className="analytics-approval-split">
      <StatusBreakdown title="Current state of requests created in range" counts={approvals.createdByState} nested/>
      <StatusBreakdown title="Decisions in range" counts={approvals.decisionsByAction} nested/>
    </div>
  </section>;
}

function AgentPerformanceTable({ agents }: { agents: Agent[] }) {
  return <section className="ws-panel">
    <div className="ws-panel-header"><div><h2>Assistant performance</h2>
      <p>Workflow step outcomes for each attempt, including retries.</p></div></div>
    <div className="ws-table-wrap analytics-agent-scroll" tabIndex={0} role="region" aria-label="Assistant performance data">
      <table className="ws-table"><thead><tr>
        {['Assistant', 'Succeeded', 'Failed', 'Skipped', 'Running', 'Success rate', 'Avg. successful duration'].map(name =>
          <th key={name} scope="col">{name}</th>)}
      </tr></thead><tbody>{agents.map(agent => <tr key={agent.agent}>
        <th scope="row">{workflowStepName(agent.agent)}</th><td>{integer.format(agent.succeeded)}</td><td>{integer.format(agent.failed)}</td>
        <td>{integer.format(agent.skipped)}</td><td>{integer.format(agent.running)}</td>
        <td>{rate(agent.successRate)}<small>{samples(agent.successRate.sampleCount, 'terminal attempt')}</small></td>
        <td>{average(agent.successfulDuration)}<small>{samples(agent.successfulDuration.sampleCount, 'timed attempt')}</small></td>
      </tr>)}</tbody></table>
    </div>
  </section>;
}
