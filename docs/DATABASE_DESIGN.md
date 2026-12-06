# Initial database design

The initial schema uses PostgreSQL 17, pgvector and Flyway migrations owned by Spring. The tables below are logical definitions. All IDs are UUIDs, timestamps are UTC `timestamptz`, and required fields are non-null unless a lifecycle condition makes them optional.

Phase 2 implements users, organizations, memberships, membership roles and workspace-selection audit events. Compose initializes pgvector and separates the migration owner from the runtime role. The runtime role obtains credentials and membership data through narrow database functions and uses transaction-local scope for tenant reads and audit inserts. The remaining tables describe later phases.

Phase 3 creates departments and enquiries, extends audit events with enquiry and status references, and applies forced row-level security to both new tables. It stores manual customer contact, source, category, priority, tenant-scoped department, optimistic version and idempotency fields. The current lifecycle is PENDING, PROCESSING, AWAITING_APPROVAL and RESOLVED. Formal workflow runs and approval records follow in later phases. Synthetic fixtures are seeded separately at startup and marked on the record.

Phase 4 creates `workflow_policies`, `workflow_runs`, `workflow_jobs` and `workflow_steps` under forced row-level security. The database enforces one active run per enquiry and deduplicates request keys. A narrow queue claim function exposes tenant and run identifiers plus a short lease. Each progress write and terminal commit verifies the lease. Attempt and agent keys preserve retry history. Workflow results include cited policy excerpts. The queue and enquiry transition commit with their audit events.

## Tables

Phase 6 adds tenant-scoped `approval_requests`, `approval_drafts` and `approval_events` in V5. Reviews reference the same-tenant workflow and enquiry. The current draft references an immutable revision with exact recipient, subject, body and author. The approval history has a unique decision per revision. The migration adopts existing eligible draft-ready enquiries and leaves the workflow evidence and other records in place. The enquiry gains an APPROVED status to distinguish review approval from resolution.

Phase 5 adds `knowledge_documents` with tenant-scoped content digest, source bytes, metadata, revision, lease, attempts and processing status. `knowledge_chunks` stores 384-dimensional vectors linked by tenant and document, with unique revision ordinals. Edits and reprocessing increment the revision and remove old chunks in the same transaction. Only ready documents whose profile matches the query can participate in retrieval. Deletion cascades to chunks. Historic workflow citations retain the excerpts used in that run, and audit events retain document identifiers. The existing database volume remains attached during the additive V4 migration.

Every tenant-owned table includes `org_id` and uses `(org_id, id)` as its primary key unless a key is specified below. Tenant-owned relationships carry both columns through foreign keys. Use restrictive deletes for historical records and explicit archival workflows.

| Table | Key fields and rules |
|---|---|
| `users` | Global `id`, unique normalized sign-in email, optional verified email timestamp, password hash, state, created time. Synthetic fixtures can seed verified identities. |
| `system_user_roles` | Global `(user_id, role)`. Stores provisioner assignment. |
| `organizations` | Global `id`, unique slug, name, state, created time. |
| `memberships` | `(org_id, user_id)`, state, joined time. References global user and organization. |
| `membership_roles` | `(org_id, user_id, role)`, FK to membership. |
| `departments` | Code unique within org, name, active flag. |
| `workflow_templates` | Org-unique slug, name, active flag. |
| `workflow_template_versions` | Template FK, version number unique per template, state, validated JSONB configuration, creator membership, published time. Published rows immutable. |
| `enquiries` | Requester membership, template version, subject, body, verified reply address snapshot, current department FK if assigned, status, row version, created and updated times. |
| `workflow_runs` | Enquiry FK, sequence unique per enquiry, state, graph/provider/config versions, captured embedding profile, typed JSONB results, attempt count, timestamps, redacted failure code. One active run per enquiry. |
| `knowledge_documents` | Title, source label, archived flag. |
| `knowledge_document_versions` | Document FK, revision, source content, state and publish time. States are DRAFT, INDEXING, PUBLISHED and SUPERSEDED. On indexing failure, return to DRAFT with a redacted failure code. Publish the replacement and supersede the prior version atomically. Retain superseded versions for citation history under retention policy. |
| `knowledge_chunks` | Document version FK, ordinal, content and approximate token count. Unique ordinal per version. |
| `knowledge_embeddings` | Chunk FK, embedding profile, `vector(384)`. Unique per chunk and profile. Introduce a separate storage shape for incompatible dimensions. |
| `workflow_evidence` | Run and chunk FKs, current job attempt number, rank and score. Unique run/attempt/chunk tuple. The retrieval transaction records the evidence actually returned to that attempt. |
| `response_revisions` | Enquiry and optional run FKs, revision number unique per enquiry, author kind and optional author membership, recipients, subject, body, content digest, created time. Immutable rows. |
| `approvals` | Enquiry and response revision FKs, expected digest, state, optional reviewer membership, reason, decided/created times. At most one pending approval per enquiry. |
| `action_executions` | Unique approval FK, channel, stable provider idempotency key, state, provider reference and timestamps. |
| `action_attempts` | Execution FK, attempt number, timestamps, outcome and redacted error code. |
| `outbox_jobs` | Kind, aggregate reference, unique business deduplication key per org/kind, state, available time, attempt count, lease expiry and fencing token. Use kind-specific FK columns and a check requiring the matching FK. |
| `idempotency_records` | Org-scoped unique principal/operation/key tuple, request digest, replayable status/resource reference, expiry. |
| `audit_events` | Append-only tenant and event IDs, recorded membership, event name, timestamp, typed attribution, resource references, optional correlation UUID, status transitions and approval revision. The detail API derives the resource type and exposes only allowlisted metadata. |

## Lifecycle

- Enquiry starts in `QUEUED` and moves through `PROCESSING` to `TRIAGE`, `READY_FOR_REVIEW` or `PROCESSING_FAILED`. An operator can correct triage or queue an eligible new run. Submitting a revision moves the enquiry to `AWAITING_APPROVAL`. Rejection or supersession returns it to `READY_FOR_REVIEW`. Approval moves it to `APPROVED`, and confirmed delivery moves it to `COMPLETED`. Delivery failure leaves the enquiry approved and is visible via the execution.
- Runs move from `QUEUED` to `RUNNING` and then `SUCCEEDED` or `FAILED`. Recoverable lease expiry or transient failure may requeue the same run with a new attempt. An explicit reprocess creates a new run after terminal failure or from triage before review submission.
- Approval states are `PENDING`, `APPROVED`, `REJECTED` and `SUPERSEDED`. Execution states are `QUEUED`, `SENDING`, `SENT`, `FAILED` and `UNCERTAIN`. A send lease that expires after dispatch may have started is treated as uncertain. Only a confirmed safe failure can requeue the original approved execution. The local MVP exposes UNCERTAIN as an investigation outcome and leaves reconciliation-driven state changes for a later provider integration.

## Integrity and indexing

- Enforce enquiry/revision consistency with composite foreign keys that include the enquiry ID. Lock the enquiry before the approval in all review and edit paths. Create one execution only from a committed approval transaction that also enqueues delivery and appends the audit event. Use database uniqueness as the final guard against duplicate execution.
- Use check constraints for allowed states, positive sequence numbers, ranges and conditional timestamps. Commit enquiry intake, initial run, audit event and job atomically. Use optimistic versions and row locks on decision paths.
- Index tenant inbox by `(org_id, status, created_at, id)`, reviewer queue by pending status and creation time, and audit by `(org_id, occurred_at, id)`. Index FK columns and queue claims by state and availability, plus expired leases. Filter analytics by indexed tenant and UTC dates.
- Retrieve exact cosine top-k over visible published chunks for the active profile. Validate nonzero vectors and ensure query and stored vectors share a profile. Stable tie-breaking uses chunk ID. Benchmark HNSW only when the exact path misses latency targets. Include filtered-recall tests. [pgvector](https://github.com/pgvector/pgvector)

## Tenant policy and migration order

Set tenant context with transaction-local `set_config` from authenticated, authorized scope. Enable and force row-level security on tenant-owned tables, with both read and write policies and fail-closed missing context. Application and worker roles are non-owners without bypass privileges. Identity lookup, membership discovery and job claiming use narrowly granted capabilities with fixed search paths. The job-claim function runs as a dedicated non-owner role with an explicit outbox-only policy and grants limited to claim columns. Revoke public execution and grant it only to workers. Audit inserts use tenant scope and runtime roles have no audit update or delete grant. Record configuration changes, routing overrides, review decisions and delivery transitions with actor, target and correlation IDs in the same transaction as each state change. The AI service has no database credentials. Test cross-tenant joins, absent context, pool reuse and background claims using the real runtime roles. [PostgreSQL row security](https://www.postgresql.org/docs/17/ddl-rowsecurity.html)

Migrate extension and identities first, then organizations and memberships, templates and enquiry state, knowledge and workflow results, and finally review, delivery, queues and audit. Apply policies and grants alongside each migration. Use separate demo seeding. Retain versions and audit records according to a documented data lifecycle, with verified backup and restore before production use.
