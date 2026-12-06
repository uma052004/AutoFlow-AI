import { useEffect, useState } from 'react';
import type { FormEvent } from 'react';
import { createRoot } from 'react-dom/client';
import { ApiError, orgs, request, write } from './workspace/api';
import type { Membership, Session } from './workspace/api';
import { WorkspaceApp } from './workspace/Workspace';
import './styles.css';

const stages = [
  ['Receive', 'Enquiry received', 'A customer reports a duplicate charge on their latest invoice.'],
  ['Classify', 'Billing enquiry identified', 'The enquiry is classified as a billing dispute, and the invoice reference is captured.'],
  ['Retrieve', 'Policy evidence retrieved', 'The workflow finds the duplicate payment policy and its refund criteria.'],
  ['Route', 'Draft ready for Billing', 'The workflow recommends Billing and prepares a suggested response supported by policy evidence.'],
  ['Review', 'Human review required', 'A reviewer checks the recipient and draft before any external message can be sent.'],
] as const;
const industries = [
  ['HR', 'Employee requests', 'Classify policy and benefits questions, then route sensitive cases to the appropriate HR team.'],
  ['Finance', 'Billing and invoice exceptions', 'Extract invoice references and prepare a consistent handoff for finance review.'],
  ['IT services', 'Support triage', 'Identify the affected service, surface relevant runbooks and route the ticket to the right queue.'],
  ['Compliance', 'Review intake', 'Capture the facts and supporting evidence so a reviewer can make an informed decision.'],
] as const;

function Brand() {
  return <a className="brand" href="#" aria-label="AutoFlow AI home"><span className="brand-mark" aria-hidden="true"><i/><i/><i/></span>AutoFlow <b>AI</b></a>;
}

function Workflow() {
  const [step, setStep] = useState(0);
  const [playing, setPlaying] = useState(false);
  useEffect(() => {
    if (!playing) return;
    const timer = window.setInterval(() => setStep(value => {
      if (value < stages.length - 1) return value + 1;
      return value;
    }), 2300);
    return () => window.clearInterval(timer);
  }, [playing]);
  useEffect(() => {
    if (step === stages.length - 1) setPlaying(false);
  }, [step]);
  return <div className="workflow" id="demo">
    <header><span className="signal"/><b>Workflow preview</b><span className="simulation">Synthetic example</span></header>
    <div className="workflow-body">
      <div className="example"><span>EMAIL</span><strong>Duplicate charge on invoice INV-1042</strong></div>
      <div className="track" aria-label="Workflow steps">
        {stages.map(([label], index) => <button type="button" key={label} className={index === step ? 'active' : ''} aria-pressed={index === step} onClick={() => { setPlaying(false); setStep(index); }}><span aria-hidden="true">{['✦','◈','⊞','↳','✓'][index]}</span>{label}</button>)}
      </div>
      <div className="stage" aria-live="polite"><strong>{stages[step][1]}</strong><p>{stages[step][2]}</p></div>
      <div className="workflow-footer"><span>{step + 1} of {stages.length} steps</span><button type="button" onClick={() => {
        if (playing) { setPlaying(false); return; }
        if (step === stages.length - 1) setStep(0);
        setPlaying(true);
      }}>{playing ? 'Pause demo' : 'Play demo'}</button></div>
    </div>
  </div>;
}

function SignIn() {
  const [workspace, setWorkspace] = useState<Session | null>(null);
  const [status, setStatus] = useState('');
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    let current = true;
    request('/me').then(result => result.json()).then(data => { if (current) setWorkspace(data); }).catch(() => {});
    return () => { current = false; };
  }, []);

  async function login(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const fields = new FormData(event.currentTarget);
    setBusy(true);
    setStatus('');
    try {
      await write('/auth/login', 'POST', new URLSearchParams({
        email: String(fields.get('email')), password: String(fields.get('password')),
      }));
      setWorkspace(await (await request('/me')).json());
    } catch (error) {
      const code = error instanceof ApiError ? error.status : 0;
      setStatus(code === 401 ? 'Check your email and password.' : code === 429 ? 'Please wait before trying again.' : 'Sign-in is temporarily unavailable.');
    } finally {
      setBusy(false);
    }
  }

  async function select(membership: Membership) {
    setBusy(true);
    setStatus('');
    try {
      await write('/orgs/' + membership.organizationId + '/selection', 'POST');
      window.location.assign('/workspace/' + membership.organizationId + '/overview');
    } catch {
      setStatus('This workspace is unavailable. Sign in again if your session expired.');
    } finally { setBusy(false); }
  }

  const organizations = workspace ? orgs(workspace) : [];

  return <section className="signin" id="signin" aria-labelledby="signin-title">
    <div><p className="eyebrow">WORKSPACE ACCESS</p><h2 id="signin-title">{workspace ? 'Choose a workspace' : 'Sign in to AutoFlow AI'}</h2><p>{workspace ? workspace.user.email : 'Use a provisioned account to access your organization.'}</p></div>
    <div>
      {workspace ? <div className="account">
        {organizations.map(org => <button disabled={busy} className="button secondary workspace-choice" key={org.organizationId} onClick={() => void select(org)}>{org.name}</button>)}
        {organizations.length === 0 && <p>No active workspace memberships.</p>}
        <button className="button" disabled={busy} onClick={async () => {
          setBusy(true);
          try { await write('/auth/logout', 'POST'); setWorkspace(null); setStatus(''); }
          catch { setStatus('Sign-out failed. Please try again.'); }
          finally { setBusy(false); }
        }}>Sign out</button>
      </div> : <form onSubmit={login}>
        <label>Email<input name="email" type="email" autoComplete="username" required maxLength={254}/></label>
        <label>Password<input name="password" type="password" autoComplete="current-password" required maxLength={72}/></label>
        <button className="button" disabled={busy}>{busy ? 'Signing in…' : 'Sign in'}</button>
      </form>}
      {status && <p className="error" role="alert">{status}</p>}
    </div>
  </section>;
}

function App() {
  const [industry, setIndustry] = useState(0);
  return <>
    <a className="skip" href="#main">Skip to content</a>
    <header className="nav-shell"><div className="container nav"><Brand/><nav aria-label="Main navigation"><a href="#how">How it works</a><a href="#agents">Assistants</a><a href="#industries">Use cases</a></nav><a className="nav-auth" href="#signin">Sign in</a></div></header>
    <main id="main">
      <section className="hero"><div className="container hero-grid">
        <div className="hero-copy"><p className="eyebrow"><span/> CUSTOMER ENQUIRY AUTOMATION</p>
          <h1>From enquiry<br/>to <em>resolution.</em></h1>
          <p>Classify customer enquiries, find relevant policies, and prepare suggested responses with AI assistance. Your team reviews every external message before it is sent.</p>
          <div className="actions"><a className="button" href="#signin">Get started</a><a className="button secondary" href="#demo">Explore the workflow</a></div>
        </div>
        <Workflow/>
      </div></section>
      <section className="principles" aria-label="Workflow safeguards"><div className="container"><span>Tenant-scoped knowledge</span><span>Human approval</span><span>Auditable decisions</span></div></section>
      <section id="how" className="section container"><p className="eyebrow">HOW IT WORKS</p><h2>A clear path for every enquiry</h2>
        <div className="process">
          <article><span aria-hidden="true">↳</span><h3>Capture the request</h3><p>Start with the customer’s message and extract the information your team needs.</p></article>
          <article><span aria-hidden="true">◈</span><h3>Prepare a response</h3><p>Find relevant policy, identify the right department and draft a reply with evidence.</p></article>
          <article><span aria-hidden="true">✓</span><h3>Review before sending</h3><p>A person approves the exact message. The decision becomes part of the audit trail.</p></article>
        </div>
      </section>
      <section id="agents" className="agents"><div className="container section split"><div><p className="eyebrow">WORKFLOW ASSISTANTS</p><h2>Specialists for each step</h2><p>Assistants handle classification, policy lookup, and drafting. Recommendations and supporting evidence stay together for review.</p></div>
        <dl>{[['Classification','Identify what the enquiry is about.'],['Extraction','Pull out facts and highlight missing details.'],['Knowledge retrieval','Find relevant material within the organization.'],['Routing and drafting','Recommend an owner and prepare a response.']].map(([name, detail]) => <div key={name}><dt>{name}</dt><dd>{detail}</dd></div>)}</dl>
      </div></section>
      <section id="industries" className="section container split"><div><p className="eyebrow">INDUSTRY USE CASES</p><h2>One workflow pattern. More applications.</h2><p>Examples of how the platform can extend beyond customer enquiries.</p></div>
        <div className="industry"><div className="selectors" aria-label="Industry examples">{industries.map(([label], index) => <button type="button" key={label} aria-pressed={index === industry} onClick={() => setIndustry(index)}>{label}</button>)}</div><article aria-live="polite"><h3>{industries[industry][1]}</h3><p>{industries[industry][2]}</p></article></div>
      </section>
      <div className="container"><SignIn/></div>
    </main>
    <footer><div className="container"><Brand/><p>Business Workflow Automation</p><a href="#how">How it works</a></div></footer>
  </>;
}

const inWorkspace = /^\/workspace(?:\/|$)/.test(window.location.pathname);
createRoot(document.getElementById('root')!).render(inWorkspace ? <WorkspaceApp/> : <App/>);
