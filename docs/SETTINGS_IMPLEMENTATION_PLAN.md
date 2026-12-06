# Settings implementation plan

Status: implemented. This document records the approved first release for workspace administration and personal preferences.

## Documented requirements and current capabilities

| Area | Existing requirement | Pre-Settings baseline |
|---|---|---|
| Workspace configuration | Requirements assign tenant configuration to `ORG_ADMIN`. API Design proposes `PATCH /orgs/{orgId}`. | `GET /orgs/{orgId}` returns the workspace summary to active members. The organization stores a name, slug, and active flag. The update endpoint and editable field list are missing. |
| Memberships | Tenant admins manage existing users, roles, and states. API Design requires at least one active admin after membership changes. | `/me` exposes the caller's own active memberships. Tenant-scoped roster and mutation endpoints are missing. Forced RLS and narrow identity functions exist. Current runtime grants do not provide a general membership administration path. |
| Departments | Admins manage departments, with member read access planned. | `GET /orgs/{orgId}/departments` returns active departments to the existing enquiry read roles. Intake and workflow candidate selection already use active tenant departments. Department writes and an administrative view of inactive records are missing. The physical table has a name and active flag. The logical design mentions a department code without a current schema field or business use. |
| Personal preferences | Architecture calls for UTC storage and rendering in the user's timezone. Preference persistence and UI behavior are unspecified. | The frontend formats operational timestamps using the browser timezone. No preference API or table exists. Analytics and Audit Logs date filters explicitly use UTC days. |
| Settings UI and audit | The workspace design calls for accessible feature screens. The database design calls for configuration changes to be audited with actor and target. | Settings appears as planned in the sidebar. The existing audit writer captures a human actor, but its typed resource references do not yet represent membership or department administration. Local demo fixtures do not provision an `ORG_ADMIN`. |

Reviewed sources include `AGENTS.md`, Requirements, Architecture, Database Design, API Design, the Development Roadmap, the tenant and enquiry migrations, the workspace controller, and the audit writer.

## First-release scope

1. **Workspace profile.** Display name and read-only workspace identity. An admin can rename the workspace. Keep the stable slug and UUID for identity and routing.
2. **Members.** An admin can browse a bounded roster, add an existing eligible account by exact email, and update tenant roles or active state. Show active and inactive memberships. Deactivation retains historical references. Every active membership has at least one tenant role.
3. **Departments.** An admin can list, create, rename, deactivate, or reactivate departments. Historical enquiries retain their department links. Active-only selectors keep their established behavior, and the application revalidates active department assignment when it commits a new selection. Verify how a workflow handles a candidate deactivated after its run started.
4. **My preferences.** An authenticated user can view their sign-in email and set one personal timezone preference, shared across their workspaces. The default follows the device. Apply the preference to operational timestamp presentation. Analytics and Audit Logs date filters, CSV UTC timestamps, storage, and API semantics retain their UTC basis.

Keep organization provisioning, invitations, password and email changes, billing, retention controls, branding uploads, AI provider settings, template publishing, approval rules, and external communications outside this release.

## API and persistence

Paths below are relative to `/api/v1`. Use typed DTOs, structured validation problems, and existing authentication and CSRF handling.

| Method and path | Access and behavior |
|---|---|
| `GET /orgs/{orgId}` | Active member. Preserve the existing summary for current callers. |
| `GET /orgs/{orgId}/settings` | Active member. Return the workspace profile and profile version. |
| `PATCH /orgs/{orgId}` | `ORG_ADMIN`. Update the display name with an expected version. |
| `GET /orgs/{orgId}/memberships` | `ORG_ADMIN`. Bounded roster with member ID, account email, tenant roles, state, and version. |
| `POST /orgs/{orgId}/memberships` | `ORG_ADMIN`. Create membership for an existing eligible account with an explicit tenant role set. Duplicate membership returns 409. |
| `PATCH /orgs/{orgId}/memberships/{userId}` | `ORG_ADMIN`. Change roles or state using the membership version. Reactivation uses the same endpoint. |
| `GET /orgs/{orgId}/settings/departments` | `ORG_ADMIN`. Bounded administrative list including inactive departments and versions. Preserve the existing enquiry department list contract. |
| `POST /orgs/{orgId}/departments` | `ORG_ADMIN`. Create an active department with a validated name. |
| `PATCH /orgs/{orgId}/departments/{departmentId}` | `ORG_ADMIN`. Rename or toggle active state using the department version. |
| `GET /me/preferences`, `PATCH /me/preferences` | Authenticated account only. Return or update the personal timezone, using the current principal and an expected version. |

Reuse organizations, memberships, membership roles, and departments. Use additive version fields where required and a small self-scoped preferences table. Existing accounts with no preference row use device timezone. Keep storage typed and let the database enforce tenant keys and uniqueness. Use narrowly scoped account lookup for membership assignment and self identification. Return no credentials, global directory, other workspace affiliations, or personal preferences in the roster.

## Security and validation

- Resolve the actor from the session and reload authorization on each request. Use transaction-local tenant scope with forced RLS, tenant-qualified joins, and the non-owner runtime role. Self-preference access binds the authenticated user ID through a narrow lookup, with no caller-selected account ID or tenant dependency.
- Require CSRF on every mutation. Return 401 for no session, 403 for an insufficient role, 404 for inaccessible workspaces or out-of-tenant record IDs, 400 for invalid input, and 409 for stale versions or invariant conflicts. Avoid error messages that expose account or tenant details.
- Allow only explicit mutation fields. Propose trimmed display and department names of 1–120 characters with control characters rejected. Keep existing department name uniqueness semantics after trimming. Accept supported IANA timezone IDs or null for device default. Restrict roster size and allow only schema-defined tenant roles.
- Serialize membership and role mutations per workspace. Recheck the actor's admin authority after obtaining the workspace-scoped lock and protect the last active admin against concurrent demotion or deactivation. Changes take effect on the next authorization check. Membership changes never grant global roles or bypass business-role checks.
- Append an audit event in the same transaction as each successful workspace, membership, or department change. Define typed target IDs and allowlisted change types. Exclude submitted labels, target emails, credentials, and raw settings payloads from metadata. Preserve existing audit list and CSV column contracts.
- Define deliberate admin bootstrap before enabling the write routes. Test that fixture startup cannot silently re-grant removed roles after a restart. Use isolated admin fixtures and retain existing demo credentials and business assignments.

## UI integration

Enable `/workspace/{orgId}/settings` in the existing workspace shell. Show personal preferences and workspace information to active members. Show Members and Departments to admins, including admins who hold no business roles. Use existing forms, alerts, buttons, and navigation styles. Load data per workspace, cancel stale requests, clear prior tenant form state on switching, and refresh the workspace label after a successful rename. Provide responsive tables, keyboard navigation, labeled controls, loading and empty states, recovery on errors, and explicit confirmation for deactivation or access-changing operations.

## Implementation sequence and acceptance

| Step | Acceptance criteria |
|---|---|
| 1. Finalize rules and fixtures | Confirm the permission matrix, field limits, preference scope, membership eligibility, audit targets, and first-admin bootstrap. Prepare two tenant fixtures with an admin, non-admin, and a multi-tenant user. |
| 2. Implement backend and migrations | Add the approved endpoints and typed contracts. Values persist across restarts. Swagger documents access, validation, optimistic conflicts, and response shapes. Migrations preserve existing records and audit compatibility. |
| 3. Verify security and concurrency | Exercise unauthenticated, insufficient-role, cross-tenant, stale-version, invalid-input, and missing-CSRF requests. Verify fail-closed RLS and pooled connection reuse. Concurrent demotions or deactivations leave an active admin. Revoked privileges take effect on the next request. Audit appends commit with successful changes and roll back with failures. |
| 4. Implement and verify Settings UI | Admin-only controls and personal preferences match the real API. Verify saves, conflict recovery, tenant switching, read-only states, keyboard and mobile use, and timezone rendering with UTC filter and export behavior preserved. |
| 5. Final regression | Run Java unit tests, real PostgreSQL API and migration checks, frontend build and browser suites, and existing workflow, approval, knowledge, analytics, and audit regressions. Rebuild the local stack and confirm health. Verify inactive departments cannot be newly assigned and historical references remain readable. |

## Approved decisions

- Workspace display name and personal timezone are the sole editable workspace profile and personal preference fields.
- A tenant administrator may assign any existing tenant role to an active, verified existing account matched by normalized exact email. Self-demotion is allowed while another active administrator remains.
- First-admin bootstrap is a deliberate database operator command for an existing eligible member in a workspace with zero active admins. Demo seeding assigns baseline roles only when it creates a membership.
- Departments use names. Workflow completion locks and rechecks the candidate in the same tenant transaction. If it has become inactive, the result goes to manual triage and creates no approval.

## Local first-admin provisioning

Run only when deliberately assigning administration to the named account in an existing workspace. Use the workspace slug and an active verified existing member account. Leave existing demo roles alone unless you intend to grant one of those accounts administrative access.

```powershell
$workspaceSlug = '<workspace-slug>'
$memberEmail = '<existing-member-email>'
Get-Content -Raw -LiteralPath scripts/Provision-FirstWorkspaceAdmin.sql |
    docker compose exec -T db psql -X -U postgres -d autoflow -v "workspace=$workspaceSlug" -v "email=$memberEmail"
```

The database operation locks the workspace, requires zero active administrators, increments the membership version and appends a system audit event in one transaction. Sign in and open Settings after provisioning. Further grants are managed by an existing admin in Settings.

## Verification commands

Run from the workspace root with the local stack healthy.

```powershell
pwsh -NoProfile -File scripts/Test-SettingsApi.ps1 -Browser
pwsh -NoProfile -File scripts/Test-SettingsApi.ps1 -Restart
```

The harness creates and cleans up separate synthetic workspace fixtures. `-Browser` adds keyboard, role, tenant-switch, conflict, timezone and mobile tests using local Chrome. Set `SETTINGS_CHROME_PATH` for a different Chromium executable. `-Restart` restarts the local backend and checks persisted workspace, preference and role values.
