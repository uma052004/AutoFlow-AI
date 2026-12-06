import { useEffect, useState } from 'react';
import { ApiError, label, orgs, request, write } from './api';
import type { Session } from './api';
import { EnquiryDetail, EnquiryForm, EnquiryInbox, OverviewView } from './Enquiries';
import { WorkflowDirectory } from './AIWorkflow';
import { KnowledgeBase } from './Knowledge';
import { ApprovalDetail, ApprovalQueue } from './Approvals';
import { AuditLogs } from './AuditLogs';
import { AnalyticsView } from './Analytics';
import { SettingsView } from './Settings';
import type { Preferences } from './Settings';
import { Link, Notice, useLoad, WorkspaceTimezone } from './ui';
import type { Scope } from './ui';
import './workspace.css';

const modules = [
  { id: 'overview', name: 'Overview', icon: '▦' },
  { id: 'enquiries', name: 'Customer Enquiries', icon: '▤' },
  { id: 'ai-agents', name: 'Assistants', icon: '✦' },
  { id: 'workflows', name: 'Workflows', icon: '⌘' },
  { id: 'knowledge', name: 'Knowledge Base', icon: '▥' },
  { id: 'approvals', name: 'Approvals', icon: '✓' },
  { id: 'analytics', name: 'Reports & Insights', icon: '▥' },
  { id: 'audit', name: 'Activity Logs', icon: '◷' },
  { id: 'settings', name: 'Settings', icon: '⚙' },
];

export function WorkspaceApp() {
  const [path, setPath] = useState(window.location.pathname);
  const [collapsed, setCollapsed] = useState(false);
  const [menu, setMenu] = useState(false);
  const [busy, setBusy] = useState(false);
  const [actionError, setActionError] = useState('');
  const { data: initialSession, error, retry } = useLoad<Session>('/me');
  const [updatedSession, setUpdatedSession] = useState<Session>();
  const session = updatedSession ?? initialSession;
  const savedPreferences = useLoad<Preferences>(session ? '/me/preferences' : '');
  const [updatedPreferences, setUpdatedPreferences] = useState<Preferences>();
  const preferences = updatedPreferences ?? savedPreferences.data;
  const available = session ? orgs(session) : [];
  const [, , id, module = 'overview', recordId, extra] = path.replace(/\/$/, '').split('/');
  const org = available.find(item => item.organizationId === id);
  const valid = !extra && modules.some(item => item.id === module) && (!recordId || ['enquiries', 'approvals'].includes(module));
  const roles = session?.memberships.filter(item => item.organizationId === id).map(item => item.role) ?? [];
  const canRead = roles.includes('OPERATOR') || roles.includes('APPROVER');
  const auditor = roles.includes('AUDITOR');
  const analyticsAccess = auditor || roles.includes('OPERATOR');
  const admin = roles.includes('ORG_ADMIN');
  const current = modules.find(item => item.id === module);
  const root = '/workspace/' + id;
  const scope = { root, api: '/orgs/' + id, operator: roles.includes('OPERATOR'), approver: roles.includes('APPROVER'), navigate };

  useEffect(() => {
    const onPop = () => { setPath(window.location.pathname); setMenu(false); };
    window.addEventListener('popstate', onPop);
    return () => window.removeEventListener('popstate', onPop);
  }, []);

  useEffect(() => {
    if (!menu) return;
    function closeOnEscape(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        setMenu(false);
        document.querySelector<HTMLButtonElement>('.ws-mobile')?.focus();
      }
    }
    document.addEventListener('keydown', closeOnEscape);
    return () => document.removeEventListener('keydown', closeOnEscape);
  }, [menu]);

  function navigate(next: string, replace = false) {
    if (window.location.pathname !== next) history[replace ? 'replaceState' : 'pushState']({}, '', next);
    setPath(next);
    setMenu(false);
    setActionError('');
    window.scrollTo(0, 0);
    requestAnimationFrame(() => document.getElementById('workspace-content')?.focus({ preventScroll: true }));
  }

  async function changeWorkspace(orgId: string) {
    setBusy(true);
    setActionError('');
    try {
      await write('/orgs/' + orgId + '/selection', 'POST');
      const targetAnalytics = module === 'analytics' && session?.memberships.some(
        item => item.organizationId === orgId && ['OPERATOR', 'AUDITOR'].includes(item.role));
      navigate('/workspace/' + orgId + (module === 'settings' ? '/settings' : targetAnalytics ? '/analytics' : '/overview'));
    } catch (failure) {
      showError(failure);
    } finally { setBusy(false); }
  }

  function showError(failure: unknown) {
    if (failure instanceof ApiError && failure.status === 401) window.location.replace('/#signin');
    else setActionError(failure instanceof Error ? failure.message : 'The operation failed.');
  }

  async function refreshSession() {
    setUpdatedSession(await (await request('/me')).json());
  }

  async function logout() {
    setBusy(true);
    setActionError('');
    try {
      await write('/auth/logout', 'POST');
      window.location.replace('/#signin');
    } catch (failure) {
      showError(failure);
      setBusy(false);
    }
  }

  if (!session || !org) {
    return <main className="ws-gate" id="workspace-content" tabIndex={-1}>
      <section className="ws-panel">
        <a className="ws-wordmark" href="/">AutoFlow <b>AI</b></a>
        <h1>{session && id ? 'Workspace unavailable' : 'Choose a workspace'}</h1>
        {error && <Notice error retry={retry}>{error}</Notice>}
        {!session && !error && <Notice>Checking your session…</Notice>}
        {session && available.length === 0 && <Notice>No active workspace memberships.</Notice>}
        {available.map(item => <button className="ws-button ws-outline" key={item.organizationId} disabled={busy}
          onClick={() => void changeWorkspace(item.organizationId)}>{item.name}</button>)}
        {session && <button className="ws-button ws-outline" disabled={busy} onClick={() => void logout()}>Sign out</button>}
        {actionError && <Notice error>{actionError}</Notice>}
      </section>
    </main>;
  }

  const heading = !valid ? 'Page unavailable' : module === 'enquiries' && recordId
    ? recordId === 'new' ? 'New enquiry' : 'Enquiry details' : current?.name;
  return <WorkspaceTimezone value={preferences?.timezone ?? null}><div className={'ws-shell' + (collapsed ? ' ws-collapsed' : '')}>
    <a className="skip" href="#workspace-content">Skip to workspace content</a>
    {menu && <button className="ws-scrim" aria-label="Close navigation" onClick={() => setMenu(false)}/>}
    <aside id="workspace-navigation" className={'ws-sidebar' + (menu ? ' ws-open' : '')}>
      <div className="ws-brand"><span aria-hidden="true">▰</span><a className="ws-wordmark" href="/">AutoFlow <b>AI</b></a></div>
      <nav aria-label="Workspace modules">{modules.map(item => {
        const restricted = item.id === 'audit' ? !auditor : item.id === 'analytics' ? !analyticsAccess : item.id === 'knowledge'
          ? !canRead && !admin : item.id !== 'settings' && !canRead;
        return restricted
          ? <div key={item.id} className="ws-nav-item ws-planned" title={item.name}>
              <span aria-hidden="true">{item.icon}</span><span className="ws-nav-name">{item.name}</span>
              <small className="ws-nav-note">{restricted ? 'Restricted' : 'Planned'}</small>
            </div>
          : <Link key={item.id} to={root + '/' + item.id} navigate={navigate} current={item.id === module} className="ws-nav-item">
              <span aria-hidden="true">{item.icon}</span><span className="ws-nav-name">{item.name}</span>
            </Link>;
      })}</nav>
    </aside>
    <div className="ws-body">
      <header className="ws-top">
        <button className="ws-toggle ws-desktop" type="button" aria-controls="workspace-navigation" aria-expanded={!collapsed}
          onClick={() => setCollapsed(value => !value)} aria-label={collapsed ? 'Expand navigation' : 'Collapse navigation'}>☰</button>
        <button className="ws-toggle ws-mobile" type="button" aria-controls="workspace-navigation" aria-expanded={menu}
          onClick={() => setMenu(value => !value)} aria-label={menu ? 'Close navigation' : 'Open navigation'}>☰</button>
        <label className="ws-switch"><span className="ws-sr">Switch workspace</span>
          <select aria-label="Switch workspace" value={org.organizationId} disabled={busy}
            onChange={event => void changeWorkspace(event.target.value)}>
            {available.map(item => <option key={item.organizationId} value={item.organizationId}>{item.name}</option>)}
          </select>
        </label>
        <div className="ws-profile" title={session.user.email}><span aria-hidden="true">{session.user.email[0]?.toUpperCase()}</span>
          <div><strong>{session.user.email}</strong><small>{roles.map(label).join(' · ')}</small></div>
        </div>
        <button className="ws-button ws-outline ws-logout" disabled={busy} onClick={() => void logout()}>Sign out</button>
      </header>
      <main className="ws-content" id="workspace-content" tabIndex={-1}>
        {actionError && <Notice error>{actionError}</Notice>}
        <header className="ws-heading">
          <div><p>{org.name}</p><h1>{heading}</h1></div>
          {scope.operator && (module === 'overview' || module === 'enquiries' && !recordId) &&
            <Link className="ws-button" to={root + '/enquiries/new'} navigate={navigate}>New enquiry</Link>}
        </header>
        {!valid ? <Notice error>This workspace page is unavailable.</Notice> :
          module === 'audit' ? auditor ? <AuditLogs key={id} scope={scope}/> : <Notice error>You need the auditor role to view activity.</Notice> :
          module === 'analytics' ? analyticsAccess ? <AnalyticsView key={id} scope={scope}/> :
            <Notice error>You need the operator or auditor role to view reports.</Notice> :
          module === 'settings' ? <SettingsView key={id} scope={scope} admin={admin} preferences={preferences}
            preferenceError={savedPreferences.error} onPreferences={setUpdatedPreferences}
            reloadPreferences={() => { setUpdatedPreferences(undefined); savedPreferences.retry(); }}
            refreshSession={refreshSession}/> :
          module === 'knowledge' ? canRead || roles.includes('ORG_ADMIN')
            ? <KnowledgeBase key={id} scope={scope} writable={scope.operator || roles.includes('ORG_ADMIN')}/>
            : <Notice error>Your workspace role does not have knowledge access.</Notice> :
          !canRead ? <Notice error>Your workspace role does not have enquiry access.</Notice> :
          module === 'overview' ? <OverviewView key={id} scope={scope}/> :
          module === 'approvals' ? recordId ? <ApprovalDetail key={id + recordId} scope={scope} id={recordId}/> :
            <ApprovalQueue key={id} scope={scope}/> :
          module === 'ai-agents' || module === 'workflows' ? <WorkflowDirectory key={id + module} scope={scope} showAgents={module === 'ai-agents'}/> :
          recordId === 'new' ? scope.operator ? <EnquiryForm key={id} scope={scope}/> : <Notice error>Creating enquiries requires the operator role.</Notice> :
          recordId ? <EnquiryDetail key={id + recordId} id={recordId} scope={scope}/> :
          <EnquiryInbox key={id} scope={scope}/>}
      </main>
    </div>
  </div></WorkspaceTimezone>;
}
