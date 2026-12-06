# AutoFlow AI portfolio demonstration

## Architecture

```mermaid
flowchart LR
    User["Operator or reviewer"]
    subgraph Edge["Public HTTPS edge"]
        Caddy["Caddy · TLS"]
    end
    subgraph App["Private application network"]
        Web["Nginx · React and TypeScript"]
        API["Spring Boot · Session, CSRF and authorization"]
        Worker["Spring workflow worker"]
        AI["FastAPI · LangGraph"]
    end
    subgraph Data["Private database network"]
        DB[("PostgreSQL · pgvector and tenant RLS")]
    end
    Groq["Groq · Optional live drafting"]
    User --> Caddy --> Web --> API
    API --> DB
    API --> Worker
    Worker --> DB
    Worker --> AI
    AI -. "Structured facts and scoped evidence" .-> Groq
```

The operator creates an enquiry and starts a run. Spring authorizes the workspace operation, persists the job and retrieves tenant-scoped evidence. LangGraph classifies the request, extracts fields, recommends a department and validates the draft. Spring persists the validated result and opens an approval request. A reviewer acts on the exact draft version. Reports and Activity Logs read the resulting PostgreSQL records.

Classification, extraction and routing are rule-based in both provider modes. The portfolio setup uses deterministic local embeddings to find relevant workspace evidence in pgvector. Drafting runs in simulated mode by default. The optional Groq integration generates the actual response draft from structured facts and retrieved evidence. The UI labels live drafts and simulated recommendations. The demo ends at internal approval.

## Resume description

Built AutoFlow AI, a multi-tenant customer enquiry automation platform using React, TypeScript, Spring Boot, FastAPI, LangGraph, and PostgreSQL with pgvector. Implemented tenant-scoped retrieval, optional Groq drafting, versioned reviewer approvals, audit exports, and reporting. Verified a live Billing enquiry from browser submission through policy citation, approval, persisted audit events, and database-backed reporting.

## Two-minute walkthrough

| Time | Show and explain |
| --- | --- |
| 0:00–0:20 | Open the landing page, then switch to the workspace Overview. Explain that status and activity cards read each workspace's records. |
| 0:20–0:45 | Create the synthetic duplicate-payment enquiry below and select **Start workflow**. |
| 0:45–1:10 | Show Billing classification, extracted invoice and amount, Billing routing, and the cited policy. Point to the displayed provider label. High is the suggestion and Normal remains the assigned priority. |
| 1:10–1:35 | Open the review as an authorized reviewer. Show the draft and approve its exact version. Explain that verification and refund execution have not occurred. |
| 1:35–2:00 | Open Activity Logs and Reports & Insights. Show the approval event and the date-filtered intake and approval counts. Close on the architecture diagram and the tenant boundary. |

Prepare a previously completed synthetic run before presenting so a slow provider or an unavailable network does not interrupt the walkthrough. Use its actual provider label when showing the saved result. The original verified live run used a single relevant citation. It omitted the optional refund timeline.

For a two-minute portfolio recording, start on the public landing page, then switch to an already signed-in synthetic workspace. Create the example enquiry and start it in simulated mode if the recording must avoid provider calls. Switch to the saved Groq run at the drafting step and state that it is a separate recorded live run. Show the same run's citation and exact reviewer decision before opening reports and the activity event.

## Synthetic fixture

- Workspace: Northwind Support. Keep the policy corpus synthetic.
- Customer: Demo Customer, `demo-customer@example.test`.
- Subject: Duplicate payment on invoice INV-2026-1042.
- Message: I paid ₹5,000 for invoice INV-2026-1042 and the amount was deducted twice. Please investigate and explain what Billing needs to review my request.
- Policy: Billing reviews the invoice and payment records. A refund typically takes 5–7 business days after verification and approval.
- Expected: Billing classification and routing, High suggested priority, relevant scoped policy evidence, a draft with a clear review next step, and an internal approval checkpoint. Use the exact provider badge shown in the UI.

## Supported operations

The demo supports enquiry creation, search, status changes, and history, workflow execution and step history, knowledge upload and indexing, internal review decisions and draft edits, workspace reports, audit search and CSV export, and workspace and personal settings. Enquiry deletion, standalone assistant editing, reports export, public account enrollment, password reset, outbound delivery, and financial actions are outside the demonstrated scope. See the [feature inventory](PORTFOLIO_READINESS.md).

## Screenshot instructions

1. Start the local stack and sign into a workspace populated solely with synthetic records. Use a browser at 1440 × 900 for consistent desktop framing. Hide bookmarks, other tabs and developer tools.
2. Capture the landing page, Overview, enquiry details with the workflow results and citation, the exact approval decision, Reports & Insights, and the expanded approval event in Activity Logs.
3. Use the saved verified live run for a screenshot marked **AI-generated draft**. Keep the actual badge visible on any simulated example.
4. Review each image at full size before adding it to the repository. Exclude session identifiers, credential fields, personal browser information, private policy text and employer identifiers. Add alt text that describes the view. Keep captures outside the proposed source set until the owner approves them.

## Interview explanation

**AI engineer.** LangGraph splits intake into deterministic classification, extraction and routing, tenant-scoped retrieval, optional Groq drafting, and validation. The hosted provider receives only the structured inputs and relevant evidence needed for drafting. The validator checks citations against the retrieved IDs and rejects unsafe claims. A run records the provider mode and agent outcomes. The Spring workflow worker leases jobs and retries transient failures within a fixed bound.

**Software developer.** React uses a same-origin Spring API protected by session authentication and CSRF. Membership and roles narrow access to a workspace, and PostgreSQL row-level security provides a second boundary. An approval is tied to the exact draft revision. The enquiry, decision history, activity event and reporting metrics reconcile against the database.

Before sharing, review the candidate release tree and every image, document and fixture you intend to include. Export a sanitized source bundle from the AutoFlow AI repository only. Keep local credentials, dumps, browser profiles and environment-specific data out of the bundle. Synthetic fixtures and placeholder domains are suitable for the demo. Authorship and rights to publish every asset still require owner confirmation.
