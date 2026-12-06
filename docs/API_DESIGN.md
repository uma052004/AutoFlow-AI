# REST API design

Browser endpoints use JSON under `/api/v1`. The tenant scope `/orgs/{orgId}` requires an active membership and role on every request. Use server-managed sessions with HttpOnly, Secure in TLS environments and SameSite cookies. Protect unsafe requests with a CSRF header, including login and logout. Initial bootstrap uses local fixture credentials injected through configuration. Organization membership changes apply on the next authorization check.

## Identity and tenant configuration

| Method and path | Access | Result |
|---|---|---|
| GET /auth/csrf | Public | 200 CSRF token and header name |
| POST /auth/login | Public, throttled | 204 and rotated session. Submit form-encoded email and password, then read /me. |
| POST /auth/logout | Signed in | 204 invalidated session |
| GET /me | Signed in | 200 current identity and active organizations/roles |
| POST /orgs | Provisioner | 201 organization with initial admin membership for an existing user |
| GET /orgs/{orgId} | Member | 200 tenant summary |
| POST /orgs/{orgId}/selection | Member | 204 audited workspace selection. Subsequent requests still authorize their own tenant path. |
| GET /orgs/{orgId}/settings | Active member | 200 workspace profile with current version |
| PATCH /orgs/{orgId} | Admin | 200 updated display name and version |
| GET, POST /orgs/{orgId}/memberships | Admin | 200 roster or 201 membership for an existing user |
| PATCH /orgs/{orgId}/memberships/{userId} | Admin | 200 updated roles/state. Preserve at least one active admin. |
| GET, POST /orgs/{orgId}/departments | Operator or approver for read, admin for write | 200 active list or 201 department |
| PATCH /orgs/{orgId}/departments/{departmentId} | Admin | 200 updated department |
| GET /orgs/{orgId}/settings/departments | Admin | 200 active and inactive departments, with versions |
| GET, PATCH /me/preferences | Authenticated account | 200 personal timezone and version |

## Settings contract

Profile updates accept `{ name, version }`. Membership creation accepts `{ email, roles }`, with exact normalized email for an existing active, verified account. Membership changes accept `{ active?, roles?, version }` and serialize changes per workspace to retain an active administrator. Administrative roster and department lists accept `page` and `size`, defaulting to 1 and 30, and return `{ items, hasMore }`. Department creation accepts `{ name }`; editing accepts `{ name?, active?, version }`. The existing enquiry-oriented department read continues to return active departments for its current roles.

Personal preferences accept `{ timezone, version }`. Supply a supported IANA timezone or null for the device timezone. All PATCH requests use the last-read version. Invalid input returns 400, unavailable workspace or target returns 404, and duplicate, stale or invariant conflicts return 409. Unsafe requests retain CSRF protection. Workspace, membership and department changes are audited on successful commit.

## Enquiry and operations

The paths below are relative to `/orgs/{orgId}`.

Phase 3 implements `GET /overview`, `GET /departments`, `GET /enquiries` and `GET /enquiries/{id}` for tenant operators and approvers. Overview includes status counts, category counts, a seven-day UTC intake series and the five most recent records. Inbox accepts `q`, `status`, `category`, `priority`, `source`, `page` and `size`.

In Phase 3, operator `POST /enquiries` creates a manual case with customer name and email, subject, message, source, category, priority and optional active department. It returns 201 with a detail response and Location. A UUID `Idempotency-Key` is required. The same key and payload return the existing case. A changed payload returns 409.

Operator `PATCH /enquiries/{id}/status` accepts `status` and the last-read `version`, returns the updated detail, and responds with 409 for stale versions or invalid transitions. Detail includes audit activity. These operations neither start AI processing nor issue approval decisions. The table below describes the planned orchestration contract.

| Method and path | Access | Result |
|---|---|---|
| POST /enquiries | Requester | 202 submits enquiry and queues initial run |
| GET /enquiries | Requester (own) or operator | 200 filtered inbox |
| GET /enquiries/{id} | Requester (own), operator or approver | 200 enquiry with role-specific fields |
| PATCH /enquiries/{id}/routing | Operator | 200 assigns active department or triage, with reason |
| GET, POST /enquiries/{id}/runs | Operator | 200 run history or 202 queues eligible rerun |
| GET /runs/{runId} | Operator | 200 state, outcome and authorized evidence |
| GET, POST /enquiries/{id}/response-revisions | Operator, approver for read | 200 history or 201 immutable revision |
| GET /approvals?state= | Approver or operator | 200 latest 100 tenant reviews, optionally filtered by state |
| GET /approvals/{id} | Approver or operator | 200 original enquiry, workflow evidence, draft revisions and history |
| PATCH /approvals/{id}/draft | Operator | 200 immutable replacement draft returned to pending review |
| POST /approvals/{id}/decisions | Approver | 200 decision recorded against the exact draft revision |
| GET /executions/{id} | Operator | 200 delivery outcome and attempts |
| POST /executions/{id}/retries | Operator | 202 requeues a confirmed safe failure with original approved content. UNCERTAIN returns 409 in the MVP. |
| GET /audit-events | Auditor | 200 page of redacted audit events. Optional action and UTC date filters. |
| GET /audit-events/actions | Auditor | 200 sorted action names present in this workspace |
| GET /audit-events/export | Auditor | 200 UTF-8 CSV attachment of all matching events or 204 when none match |
| GET /audit-events/{eventId} | Auditor | 200 tenant-scoped audit detail with actor attribution and sanitized metadata |
| GET /analytics/enquiries | Operator or auditor | 200 enquiry intake, current status, category, daily intake and first-resolution averages |
| GET /analytics/dashboard | Operator or auditor | 200 enquiry, workflow, agent and approval aggregates from one read-only snapshot |

## Analytics

Under `/api/v1/orgs/{orgId}/analytics`, both endpoints accept `startDate` and `endDate` as inclusive UTC dates in `YYYY-MM-DD` format. The default is the latest 30 UTC calendar days, including today. If only an end date is supplied, the 30-day window ends on that date. If only a start date is supplied, it ends today. The maximum is 366 days.

Both endpoints return `range` and `enquiries`. Enquiries include `total`, `syntheticCount`, `byStatus`, `byCategory`, `dailyIntake` and `firstResolution`. Dashboard also returns `workflow`, `agents` and `approvals`. Rates are fractions from 0 to 1, and averages are milliseconds. Each includes its eligible `sampleCount`. Undefined values are null, absent breakdown categories have zero observations, and daily intake contains zero-count dates.

| Dashboard field | Contents and time basis |
|---|---|
| `range` | Effective `startDate`, `endDate`, and `timezone` (`UTC`). |
| `enquiries.dailyIntake` | Ordered `{ date, count }` for every day in the range. Intake counts use creation dates. `firstResolution` uses the first recorded resolution date. |
| `workflow` | `created` and `createdByState` are the intake cohort. `succeeded`, `failed`, `successRate`, `processing`, and `initialQueueWait` use the completion cohort. |
| `agents[]` | Each of the six agents includes `succeeded`, `failed`, `skipped`, `running`, `successRate`, and `successfulDuration` for attempts updated in range. |
| `approvals` | `created` and `createdByState` count requests created in range. `decisions`, `decisionsByAction`, and `reviewDuration` use decision dates and exact draft revisions. |

A rate is `{ fraction, sampleCount }`; an average is `{ averageMs, sampleCount }`. These endpoints return aggregate fields only. The workspace Analytics page loads its complete view through `/dashboard` in a single request.

The endpoints return 400 for invalid dates or ranges, 401 without authentication, 403 without an operator or auditor role, and 404 for an inaccessible workspace. Metric time bases and exclusions are specified in [the Analytics implementation plan](ANALYTICS_IMPLEMENTATION_PLAN.md).

## Audit pagination and filters

Under `/api/v1/orgs/{orgId}`, `GET /audit-events` keeps its JSON array of `{ id, event, occurredAt }`. Results are ordered by timestamp descending, then event ID descending.

| Query parameter | Behavior |
|---|---|
| `action` | Optional exact action name, such as `APPROVAL_APPROVED`. Options come from `GET /audit-events/actions`. |
| `search` | Optional exact UUID or recorded enquiry status. UUIDs match event, resource, related enquiry/run, correlation, or actor/member references visible in detail. Statuses match previous or next status. |
| `startDate` | Optional inclusive UTC start day in `YYYY-MM-DD` format. |
| `endDate` | Optional inclusive UTC end day in `YYYY-MM-DD` format. |
| `limit` | Page size from 1 to 100. The default is 100 for existing callers. |
| `cursor` | Opaque continuation token from the previous page's `X-Next-Cursor` header. |

Keep the same workspace and filters when using a cursor. Omit the cursor to restart, including after changing or clearing filters. The API omits the continuation header when the result is exhausted. Invalid cursors, dates, reversed ranges, and invalid sizes return 400. Both endpoints retain the auditor and tenant checks. Pagination is a live traversal. Refresh the first page to see events appended above an existing cursor.

Search is case-insensitive and combines with action and date filters. Supported statuses are `PENDING`, `PROCESSING`, `AWAITING_APPROVAL`, `APPROVED`, and `RESOLVED`. Unsupported terms return 400. Search uses the same tenant and auditor checks as the list. Cursor continuation requires the same search term and filters.

## Audit event detail

Call `GET /api/v1/orgs/{orgId}/audit-events/{eventId}` with an event UUID from the audit list. The response includes `id`, `action`, `timestamp`, `resourceType`, `resourceId`, `correlationId`, `actor`, and `metadata`. The list and action endpoints keep their existing response shapes and pagination behavior.

- `resourceType` is `WORKSPACE`, `MEMBERSHIP`, `DEPARTMENT`, `ENQUIRY`, `WORKFLOW_RUN`, `KNOWLEDGE_DOCUMENT`, `APPROVAL`, or `UNKNOWN`. `resourceId` can be null for older events without a resource reference. `correlationId` is the recorded workflow run UUID when captured and null when unavailable.
- `actor.kind` is `HUMAN`, `WORKER`, `SYSTEM`, or `UNKNOWN`. Human events can include the member ID, recorded email, and role used to authorize the action. Workspace selection requires membership and records no specific role. Worker events can include `initiatedByMemberId` and identify the worker as the actor. System events carry no personal identity. Legacy events use `UNKNOWN` and include `recordedMemberId` when present. Current membership data is never used to infer historical email or role.
- `metadata` can include related enquiry and workflow run IDs, known previous and next enquiry statuses, and the approval revision number. Missing actor and metadata properties are omitted. Customer content, drafts, comments, document content, credentials, tokens and raw event payloads are excluded.

The detail endpoint returns 401 without a session, 403 for an active workspace member without `AUDITOR`, and 404 when the workspace is inaccessible or the event is absent from that workspace.

## Audit CSV export

`GET /api/v1/orgs/{orgId}/audit-events/export` accepts the same `search`, `action`, `startDate`, and `endDate` parameters as the audit list. Results use the same descending timestamp and ID order. Export covers all matching rows in one read-only database snapshot and does not use a list cursor or page size.

A successful response is a private, non-cacheable `audit-events.csv` attachment with these columns in order.

`event_id,action,timestamp_utc,actor_type,actor_email,recorded_role,resource_type,resource_id,correlation_id`

Timestamps are ISO 8601 UTC. Unavailable actor and resource types use `UNKNOWN`. Other absent values are blank. Rows are quoted and escaped, and cells with formula-like prefixes receive a leading apostrophe for spreadsheet safety. No metadata payload is exported.

The endpoint returns 204 with no attachment for an empty result, 400 for invalid filters, 401 without a session, 403 when an active member lacks `AUDITOR`, and 404 for an inaccessible workspace. The API stages the file in a temporary location using batches of 256 rows, sends its exact length, and removes the staged file when the request ends.

## Knowledge and templates

Phase 5 implements the following under `/api/v1/orgs/{orgId}/knowledge`. Operators and organization admins manage documents. Approvers have read and retrieval access within their tenant. All mutations and retrieval POSTs use CSRF protection.

| Method and path | Result |
|---|---|
| GET /documents | Latest 100 documents filtered by title `q`, `category`, `kind`, and `status` |
| GET /documents/{id} | Metadata and extracted plain-text preview |
| POST /documents | 202 queues a manual entry with title, category, kind, text, chunkSize and overlap |
| POST /documents/upload | 202 queues a multipart file with the same metadata and `file` in place of `text` |
| PATCH /documents/{id} | 202 updates metadata and optionally replaces the source with text, then reindexes |
| POST /documents/{id}/reprocess | 202 queues a fresh revision of the stored source |
| DELETE /documents/{id} | 204 removes document and current searchable chunks |
| POST /search | Returns embedding profile and ranked results with document ID, chunk ID, ordinal, title, content and score. Accepts `text`, optional `topK` (1–10) and `threshold` (0.1–1). |

Duplicate raw content within one tenant returns 409. Invalid input returns 400 and an oversized multipart request returns 413. A structurally invalid PDF can be accepted for background processing and then reach FAILED. The following table describes longer-term template and publication endpoints.

FastAPI exposes private `POST /internal/v1/knowledge/index` for extraction, chunking and embedding, and `POST /internal/v1/knowledge/embed` for query vectors. Both require `X-AutoFlow-Token`. Spring owns tenant scope, persistence and ranked retrieval. The similarity threshold applies to the cosine channel. Positive full-text matches can also enter the ranked results.

The MVP uses seeded template versions and knowledge. The management endpoints in this section are planned for Phase 6. The enquiry-options endpoint is available with intake.

The paths below are relative to `/orgs/{orgId}`. Writes require tenant admin.

| Method and path | Result |
|---|---|
| GET, POST /knowledge/documents | 200 list or 201 tenant document |
| PATCH /knowledge/documents/{id} | 200 updates metadata or archives document |
| GET, POST /knowledge/documents/{id}/versions | 200 version history or 201 creates text draft |
| POST /knowledge/documents/{id}/versions/{versionId}/publish | 202 queues indexing and atomic publication after successful embedding |
| GET, POST /workflow-templates | 200 list or 201 tenant template |
| GET, POST /workflow-templates/{id}/versions | 200 version history or 201 creates draft configuration |
| GET /workflow-templates/{id}/versions/{versionId} | 200 version and configuration |
| POST /workflow-templates/{id}/versions/{versionId}/publish | 200 validates and publishes immutable version |

Tenant admins can read knowledge and template resources. Enquiry creation and review screens receive allowed template choices and evidence through business-specific projections. `GET /enquiry-options` permits requesters to list selectable published template versions.

## Contract conventions

- Intake accepts `templateVersionId`, `subject` and `body`. The one allowed recipient is taken from the requester's verified profile and stored on the enquiry. Return 422 when the address is unverified. Response revisions may edit subject and body and always reuse the snapshotted recipient. Return `id`, `status` and `runId`, with a `Location` pointing to the enquiry.
- Phase 6 submits eligible workflow drafts automatically. Review detail exposes the current numeric `version` and `revision`. Draft PATCH sends both numbers with `subject`, `body` and optional `comment`. Decision POST sends both numbers, `decision` (APPROVE, REJECT or REQUEST_REVISION), and `comment` (required for rejection and revision requests). The service locks the enquiry then the review, rejects self-review, and returns 409 for stale or closed reviews. Spring commits the decision, enquiry transition and audit entries together.
- Intake and workflow starts use `Idempotency-Key`. Scope it by actor, tenant and operation. Replay the stored result for the same payload. Return 409 for different content under the same intake key. Formal approval mutations use the numeric version and revision preconditions above.
- Use opaque cursor pagination and bounded page sizes. Return RFC 9457 problem details with stable `code`, `correlationId` and field errors where appropriate. Use 400 for invalid syntax, 401 for missing authentication, 403 for insufficient in-tenant privileges, 404 for hidden or absent resources, 409 for incompatible workflow state, 422 for invalid domain input, and 429 for throttling.
- Expose Spring OpenAPI and Swagger UI in development. Document request and response schemas, auth, pagination, errors and idempotency. Restrict operational endpoints outside local development.

## Private AI boundary

Phase 4 implements the following contracts under `/api/v1/orgs/{orgId}`.

| Method and path | Access | Result |
|---|---|---|
| POST /enquiries/{enquiryId}/runs | Operator and CSRF | 202 with the queued or existing execution and a Location. Require a UUID Idempotency-Key. Concurrent or repeated requests reuse an active or successful run. |
| GET /enquiries/{enquiryId}/runs | Operator or approver | 200 enquiry run summaries |
| GET /runs | Operator or approver | 200 latest 50 tenant run summaries |
| GET /runs/{runId} | Operator or approver | 200 run result, attempt count, duration and typed agent step history |

The worker calls FastAPI `POST /internal/v1/runs/evaluate` with the leased attempt, bounded tenant policy corpus, active department candidates and enquiry. FastAPI reports step progress to Spring `POST /internal/v1/workflow-progress`. Both use `X-AutoFlow-Token`. Spring validates callbacks against the current tenant, run and lease, and checks final citations against the exact sent evidence. Missing data, missing evidence or detected injection yields manual triage. A valid draft moves the enquiry to Awaiting approval.

Phase 2 exposes the legacy Compose-internal mock classification endpoint at `POST /internal/v1/mock/classify`. The table below describes the longer-term retrieval and embedding contracts.

| Method and path | Contract |
|---|---|
| POST FastAPI `/internal/v1/runs/evaluate` | Authenticated Spring worker sends run ID, attempt number, bounded enquiry, allowed template rules, active candidate departments, an expiring retrieval token and the captured embedding profile. Returns validated classification, facts/evidence, citations, suggested route, draft and review flags. |
| POST Spring `/internal/v1/runs/{runId}/retrieve` | AI sends bounded query embedding, profile and top-k. Short-lived token is bound to run, attempt, tenant and retrieval audience. Spring resolves tenant from the authorized claim, validates the current lease and captured profile, and records the ranked chunk IDs for the attempt before returning evidence. These recorded IDs bound the citations accepted from evaluation. |
| POST FastAPI `/internal/v1/embeddings` | Authenticated Spring indexing worker sends bounded text batches and embedding profile. Returns aligned vectors and profile metadata. |

Private calls carry correlation IDs, have deadlines, and use service authentication from environment configuration. Java validates each result against the run's captured policy and retrieval evidence. Python failures use structured error codes and retryability. The AI service has no approval or delivery endpoint.
