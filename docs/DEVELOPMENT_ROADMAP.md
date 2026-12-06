# Development roadmap

Each phase ends with a demonstrated outcome and verification evidence. Phase 1 ends with owner review before implementation.

| Phase | Deliverable | Exit criteria |
|---|---|---|
| 1. Planning | Requirements, architecture, schema, APIs, AI graph and roadmap | Documents reviewed and implementation approved. |
| 2. Foundations | Monorepo scaffold, Wrapper, locked dependencies, Compose, migrations, landing page, sessions and tenant RBAC | Clean PowerShell setup and build, validated Compose health, real PostgreSQL tenant isolation tests, generated Swagger page. |
| 3. Workspace and enquiry management | Protected dashboard, tenant-backed overview, manual intake, searchable inbox, seeded departments, status and audit history | Two demo tenants can browse their own data. Operator changes survive refresh and appear in the overview and audit history. |
| 4. Intelligence | Durable LangGraph runs, six agents, lexical retrieval over seeded tenant policies, mock mode and an opt-in drafting adapter | Zero paid calls in local verification. Test billing, other enquiry types, missing data, injection, tenant isolation and retry limits. |
| 5. Knowledge Base and RAG | PDF, TXT and Markdown indexing, tenant-scoped pgvector retrieval, knowledge management and workflow citations | Verify file handling, document lifecycle, isolation, retrieval and existing workflow behavior. |
| 6. Human review | Approval queue, versioned drafts, review decisions, comments, audit trail and policy-grounded guidance | Test two-tenant role enforcement, immutable draft history, enquiry status and concurrent decisions. |
| 7. Delivery, analytics, reuse and hardening | Delivery queue and local mail sink, analytics, template administration, accessibility and performance baselines, backup and restore | Delivery remains planned and must enforce approval of the exact draft. Reuse, audit and totals reconcile with fixtures. |

## Phase 2 sequence after approval

1. Scaffold the frontend, Spring backend and minimal FastAPI service. Include the script-only Maven Wrapper and its distribution checksum. Resolve and lock dependencies on Windows and verify Linux compatibility.
2. Add local Compose, health checks and Flyway migrations for identity, organizations, roles and audit. Verify PostgreSQL and pgvector with runtime credentials.
3. Build the responsive landing page, sign-in and tenant selection. Add Spring Security sessions, CSRF, tenant guards and development Swagger UI.
4. Seed two synthetic tenants. Exercise authenticated requests, tenant switching, cross-tenant access rejection and pooled-connection isolation. Record the clean PowerShell build and startup checks.

## Audit Logs completion

Audit Logs Step 5 adds tenant-scoped CSV export and completes the module's implementation scope. Acceptance covers filtered and unfiltered downloads across multiple batches, empty results, historical fields, CSV escaping and formula prevention, HTTP 401/403/404, PostgreSQL tenant isolation, audit integrity, keyboard and mobile behavior, and regression coverage for search, pagination and detail views.

## Analytics Dashboard

Analytics implements the five-step scope in the [approved plan](ANALYTICS_IMPLEMENTATION_PLAN.md). Operators and auditors can open the workspace dashboard, choose UTC date ranges, inspect enquiry status and intake, and view workflow, agent and approval timing and outcome metrics. PostgreSQL fixture reconciliation, single-connection tenant isolation, query benchmarks, responsive browser checks, and existing module regressions form the acceptance evidence. Delivery outcome reporting depends on a separately approved delivery implementation.

## Settings

The [Settings implementation plan](SETTINGS_IMPLEMENTATION_PLAN.md) defines workspace display names, member and department administration, and personal timezone preferences. Tenant admin changes use optimistic versions and transactional audit records. First-admin provisioning is explicit. Regression coverage includes tenant boundaries, concurrent last-admin protection, department history and workflow triage, and UTC filter and export behavior.

## Risks and dependencies

| Risk or dependency | Control and verification |
|---|---|
| Windows path, PowerShell policy or OneDrive synchronization | Invoke `npm.cmd` and `mvnw.cmd`, use the virtual environment executable, quote paths, keep database data in named volumes and confirm wrapper bootstrap from the actual workspace. |
| Toolchain and packaging drift | Verify wrapper checksum, resolve Java BOM and plugins, run Java 25 Mockito tests, resolve Python wheels and build Vite/Tailwind on Windows and Linux. Pin validated patches. |
| Docker availability and infrastructure | CLI and engine connectivity verified. Validate Compose configuration, Linux image pull, startup, extensions and health in Phase 2. |
| Tenant data leakage | Combine service checks, tenant FKs and row-level policies. Test retrieval, analytics and pool reuse across two tenants with runtime credentials. |
| AI errors and malicious content in inputs | Constrain tools, validate output and evidence, measure quality with fixtures and route uncertain cases for manual review. |
| Duplicate sends or ambiguous provider responses | Persist attempts and use stable provider keys where supported. Display uncertain outcomes and block retry in the MVP. Add reconciliation when a later provider integration can establish the delivery outcome. SMTP alone cannot guarantee exactly-once delivery. |
| Approval and resend races | Use row locks, immutable payload snapshots, uniqueness and worker leases. Test concurrent review, edits and crash recovery. |
| Template complexity or version drift | Limit config to supported declarative capabilities. Validate at publication and pin version on the enquiry. |
| Sensitive data, provider and delivery readiness | Define retention and operator access. Real providers require explicit approval, data-processing review and secrets configuration. Configure sender reputation and authentication before real mail. |

During Phase 2, verify `npm.cmd ci`, Vite production build, `mvnw.cmd verify`, Python import and Pytest, and `docker compose config` plus service readiness after scaffolding exists. Add a two-tenant smoke test and keep the same test entry points for CI.
