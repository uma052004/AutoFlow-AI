# Product requirements

The primary use case is Automated Customer Enquiry Workflow using Agentic AI. The first release supports one end-to-end customer service workflow, demonstrated with synthetic customers and two organizations. The same workflow engine will support HR requests, finance intake, document processing, IT support and compliance triage through versioned templates and constrained adapters.

## Functional scope

| Capability | Acceptance criteria |
|---|---|
| Landing page | Public responsive home explains the product and links to sign-in. |
| Authentication | Users sign in and out. Session rotation, throttling and permission checks protect privileged operations. |
| Organizations | An authorized provisioner creates organizations. Tenant admins manage active memberships and departments. One user can belong to multiple organizations with different roles. |
| Intake | Authorized requesters create and track their own enquiries. Operators see their tenant inbox. Repeat submissions with the same idempotency key create one enquiry. |
| Classify and extract | Each run produces an allowed category or an unknown result, and typed fields with evidence or explicit missing values. |
| Retrieve and route | Only tenant-published knowledge is used. A versioned routing policy maps the recommendation to an active department or a triage queue. |
| Draft response | Drafts cite retrieved evidence where applicable and clearly surface missing information. Operators can edit drafts as new revisions. |
| Review | A reviewer approves or rejects the exact recipient, subject and body. Edits require a new review. Every external message requires approval. |
| Email | Development uses an isolated mail sink. An approved message has a visible delivery state and attempts. |
| Execution and audit | Operators can inspect runs and recover eligible failures. Tenant auditors can inspect lifecycle events and decisions. |
| Audit CSV export | Auditors can export all matching events using the applied search, action and UTC date filters. The export preserves ordering, represents missing historical fields safely, protects spreadsheet cells, and limits content to the documented columns. Empty, busy, success and failure states are keyboard accessible. |
| Analytics | Workspace operators and auditors can filter enquiry, workflow, agent and approval aggregates by inclusive UTC dates. The dashboard shows sample coverage for processing, review and first-resolution times, supports keyboard chart inspection, and provides an equivalent daily data table. |
| Templates | Tenant admins configure and publish immutable versions. Customer enquiry is the first template, with industry-specific configurations after the first vertical slice. |

## MVP boundary

The MVP spans roadmap Phases 2–5. It includes the landing page, sign-in, tenant-scoped enquiry intake and inbox, one seeded workflow template per demo tenant, seeded plain-text knowledge, mock AI, triage, reviewer sign-off, local email capture and an audit timeline. The broader roadmap covers analytics, template administration and industry examples. The [Analytics implementation plan](ANALYTICS_IMPLEMENTATION_PLAN.md) defines the completed dashboard scope. Provision demo users and tenant memberships through synthetic fixtures. Organization administration can use the planned APIs as needed.

## Roles and resource access

- `PROVISIONER` is a system role for organization bootstrap. It grants no tenant business access.
- `ORG_ADMIN` manages tenant configuration, members, departments, knowledge and templates. Business privileges require the corresponding additional role.
- `REQUESTER` submits enquiries and sees customer-facing status for their own submissions.
- `OPERATOR` works the tenant queue, manages routing, edits drafts and restarts eligible processing.
- `APPROVER` reviews and decides pending approvals. The author of the current revision cannot approve it.
- `AUDITOR` reads tenant audit metadata, exports tenant audit events and reads aggregate analytics.

## Quality and scope

- Cross-tenant access must fail for guessed IDs, background jobs, vector results and aggregate queries. Include pooled-connection and concurrent approval tests.
- Plan a local synthetic baseline of p95 under 500 ms for intake and inbox queries, excluding asynchronous work, using 10,000 enquiries and 10 concurrent clients on a recorded test machine. Treat it as a verification target.
- Validate body sizes, pagination, schemas, recipient addresses and state transitions. Return actionable errors and keyboard-accessible feedback.
- Persist jobs through restarts and expose failed or uncertain delivery for investigation. Keep personal data and message content out of operational logs.
- Define retention and anonymization policies before real data use. Demo fixtures must use synthetic content and reserved addresses.
- Initial assumptions are fixture and existing-user roster provisioning, authenticated intake, plain-text knowledge ingestion and email as the only external action. SSO, public intake, attachment parsing, production deployment and additional action adapters require later scope decisions.
