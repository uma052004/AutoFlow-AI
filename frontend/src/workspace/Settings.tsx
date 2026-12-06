import { useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { ApiError, label, write } from './api';
import { Notice, useLoad } from './ui';
import type { Scope } from './ui';
import './settings.css';

export type Preferences = { email: string; timezone: string | null; version: number };
type Profile = { id: string; slug: string; name: string; version: number };
type Member = { id: string; email: string; active: boolean; roles: string[]; version: number };
type Department = { id: string; name: string; active: boolean; version: number };
type Page<T> = { items: T[]; hasMore: boolean };
const roles = ['ORG_ADMIN', 'REQUESTER', 'OPERATOR', 'APPROVER', 'AUDITOR'];
const timezones = ['UTC', ...(typeof Intl.supportedValuesOf === 'function' ? Intl.supportedValuesOf('timeZone') : [])];

function useSave() {
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<{ text: string; error?: boolean; conflict?: boolean }>();
  async function save(action: () => Promise<void>, success: string) {
    if (busy) return;
    setBusy(true);
    setMessage(undefined);
    try {
      await action();
      setMessage({ text: success });
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) {
        window.location.replace('/#signin');
        return;
      }
      setMessage({ text: error instanceof Error ? error.message : 'Unable to save settings.',
        error: true, conflict: error instanceof ApiError && error.status === 409 });
    } finally { setBusy(false); }
  }
  function feedback(reload: () => void) {
    return message && <Notice error={message.error} retry={message.conflict ? () => {
      setMessage(undefined);
      reload();
    } : undefined}>{message.text}</Notice>;
  }
  return { save, busy, feedback };
}

export function SettingsView({ scope, admin, preferences, preferenceError, onPreferences, reloadPreferences, refreshSession }: {
  scope: Scope; admin: boolean; preferences?: Preferences; preferenceError?: string;
  onPreferences: (value: Preferences) => void; reloadPreferences: () => void; refreshSession: () => Promise<void>;
}) {
  return <div className="settings">
    <div className="settings-top">
      <WorkspaceSettings endpoint={scope.api} admin={admin} refreshSession={refreshSession}/>
      <PreferenceSettings data={preferences} error={preferenceError} update={onPreferences} reload={reloadPreferences}/>
    </div>
    {admin && <>
      <MemberSettings endpoint={scope.api} refreshSession={refreshSession}/>
      <DepartmentSettings endpoint={scope.api}/>
    </>}
  </div>;
}

function Panel({ title, description, children }: { title: string; description: string; children: ReactNode }) {
  return <section className="ws-panel settings-panel" aria-label={title}>
    <header><h2>{title}</h2><p>{description}</p></header>{children}
  </section>;
}

function WorkspaceSettings({ endpoint, admin, refreshSession }: {
  endpoint: string; admin: boolean; refreshSession: () => Promise<void>;
}) {
  const { data, error, retry } = useLoad<Profile>(endpoint + '/settings');
  const form = useSave();
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!data) return;
    const name = new FormData(event.currentTarget).get('name');
    void form.save(async () => {
      await write(endpoint, 'PATCH', { name, version: data.version });
      retry();
      await refreshSession();
    }, 'Workspace name saved.');
  }
  return <Panel title="Workspace profile" description={admin ? 'Update the display name shown to members.' : 'Workspace information is read-only for your role.'}>
    {form.feedback(retry)}
    {error ? <Notice error retry={retry}>{error}</Notice> : !data ? <Notice>Loading workspace profile…</Notice> : <>
      <dl className="settings-identity">
        {!admin && <div><dt>Display name</dt><dd>{data.name}</dd></div>}
        <div><dt>Workspace slug</dt><dd>{data.slug}</dd></div>
        <div><dt>Workspace ID</dt><dd>{data.id}</dd></div>
      </dl>
      {admin && <form className="settings-form" onSubmit={submit} key={data.version}>
        <label>Display name<input name="name" defaultValue={data.name} maxLength={120} required/></label>
        <button className="ws-button" disabled={form.busy}>Save workspace name</button>
      </form>}
    </>}
  </Panel>;
}

function PreferenceSettings({ data, error, update, reload }: {
  data?: Preferences; error?: string; update: (value: Preferences) => void; reload: () => void;
}) {
  const form = useSave();
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!data) return;
    const timezone = String(new FormData(event.currentTarget).get('timezone') ?? '').trim() || null;
    void form.save(async () => {
      update(await (await write('/me/preferences', 'PATCH', { timezone, version: data.version })).json());
    }, 'Timezone preference saved.');
  }
  return <Panel title="My preferences" description="Choose how timestamps appear across your workspaces. Report filters and exports use UTC.">
    {form.feedback(reload)}
    {error && !data ? <Notice error retry={reload}>{error}</Notice> : !data ? <Notice>Loading your preferences…</Notice> :
      <form className="settings-form" onSubmit={submit} key={data.version}>
        <dl className="settings-identity"><div><dt>Sign-in email</dt><dd>{data.email}</dd></div></dl>
        <label>Timezone<input name="timezone" list="settings-timezones" defaultValue={data.timezone ?? ''}
          maxLength={100} placeholder="Device timezone" aria-describedby="timezone-default" autoComplete="off"/></label>
        <small id="timezone-default">Leave blank to follow your device.</small>
        <datalist id="settings-timezones">{timezones.map(zone => <option key={zone} value={zone}/>)}</datalist>
        <button className="ws-button" disabled={form.busy}>Save timezone</button>
      </form>}
  </Panel>;
}

function RoleFields({ selected = [] }: { selected?: string[] }) {
  return <fieldset className="settings-roles"><legend>Tenant roles</legend>
    {roles.map(role => <label key={role}><input type="checkbox" name="roles" value={role}
      defaultChecked={selected.includes(role)}/>{label(role)}</label>)}
  </fieldset>;
}

function Pager({ page, more, setPage }: { page: number; more: boolean; setPage: (page: number) => void }) {
  return <nav aria-label="Record pages" className="settings-pager">
    <button type="button" className="ws-button ws-outline" aria-disabled={page === 1}
      onClick={() => { if (page > 1) setPage(page - 1); }}>Previous</button>
    <span>Page {page}</span>
    <button type="button" className="ws-button ws-outline" aria-disabled={!more}
      onClick={() => { if (more) setPage(page + 1); }}>Next</button>
  </nav>;
}

function MemberSettings({ endpoint, refreshSession }: { endpoint: string; refreshSession: () => Promise<void> }) {
  const [page, setPage] = useState(1);
  const path = endpoint + '/memberships';
  const { data, error, retry } = useLoad<Page<Member>>(path + '?page=' + page);
  const form = useSave();
  function submit(event: FormEvent<HTMLFormElement>, member?: Member) {
    event.preventDefault();
    const input = event.currentTarget;
    const values = new FormData(input);
    const selected = values.getAll('roles');
    const active = values.has('active');
    if (selected.length && !window.confirm(member
      ? 'Apply these changes to this member’s workspace access?' : 'Grant workspace access to this account?')) return;
    void form.save(async () => {
      if (!selected.length) throw new Error('Choose at least one tenant role.');
      if (member) await write(path + '/' + member.id, 'PATCH', { roles: selected, active, version: member.version });
      else {
        await write(path, 'POST', { email: values.get('email'), roles: selected });
        input.reset();
      }
      retry();
      await refreshSession();
    }, member ? 'Membership saved.' : 'Member added.');
  }
  return <Panel title="Members" description="Manage access for existing accounts in this workspace.">
    {form.feedback(retry)}
    <details className="settings-editor"><summary>Add member</summary>
      <form className="settings-form" onSubmit={event => submit(event)}>
        <label>Existing account email<input name="email" type="email" maxLength={254} required/></label>
        <RoleFields/><button className="ws-button" disabled={form.busy}>Add existing member</button>
      </form>
    </details>
    {error ? <Notice error retry={retry}>{error}</Notice> : !data ? <Notice>Loading members…</Notice> :
      data.items.length === 0 ? <Notice>No members on this page.</Notice> :
        <div className="settings-records">{data.items.map(member =>
          <details className="settings-editor" key={member.id + ':' + member.version}>
            <summary><strong>{member.email}</strong><span>{member.active ? 'Active' : 'Inactive'} · {member.roles.map(label).join(', ')}</span></summary>
            <form className="settings-form" onSubmit={event => submit(event, member)}>
              <RoleFields selected={member.roles}/>
              <label className="settings-check"><input type="checkbox" name="active" defaultChecked={member.active}/>Active membership</label>
              <button className="ws-button" disabled={form.busy}>Save member access</button>
            </form>
          </details>)}</div>}
    <Pager page={page} more={data?.hasMore ?? false} setPage={setPage}/>
  </Panel>;
}

function DepartmentSettings({ endpoint }: { endpoint: string }) {
  const [page, setPage] = useState(1);
  const { data, error, retry } = useLoad<Page<Department>>(endpoint + '/settings/departments?page=' + page);
  const form = useSave();
  function submit(event: FormEvent<HTMLFormElement>, department?: Department) {
    event.preventDefault();
    const input = event.currentTarget;
    const values = new FormData(input);
    const name = values.get('name');
    const active = values.has('active');
    if (department?.active && !active && !window.confirm('Deactivate this department for new assignments?')) return;
    void form.save(async () => {
      const path = endpoint + '/departments';
      if (department) await write(path + '/' + department.id, 'PATCH', { name, active, version: department.version });
      else {
        await write(path, 'POST', { name });
        input.reset();
      }
      retry();
    }, department ? 'Department saved.' : 'Department created.');
  }
  return <Panel title="Departments" description="Manage department names and availability for new assignments.">
    {form.feedback(retry)}
    <details className="settings-editor"><summary>Add department</summary>
      <form className="settings-form" onSubmit={event => submit(event)}>
        <label>Department name<input name="name" maxLength={120} required/></label>
        <button className="ws-button" disabled={form.busy}>Create department</button>
      </form>
    </details>
    {error ? <Notice error retry={retry}>{error}</Notice> : !data ? <Notice>Loading departments…</Notice> :
      data.items.length === 0 ? <Notice>No departments on this page.</Notice> :
        <div className="settings-records">{data.items.map(department =>
          <details className="settings-editor" key={department.id + ':' + department.version}>
            <summary><strong>{department.name}</strong><span>{department.active ? 'Active' : 'Inactive'}</span></summary>
            <form className="settings-form" onSubmit={event => submit(event, department)}>
              <label>Department name<input name="name" defaultValue={department.name} maxLength={120} required/></label>
              <label className="settings-check"><input type="checkbox" name="active" defaultChecked={department.active}/>Available for new assignments</label>
              <button className="ws-button" disabled={form.busy}>Save department</button>
            </form>
          </details>)}</div>}
    <Pager page={page} more={data?.hasMore ?? false} setPage={setPage}/>
  </Panel>;
}
