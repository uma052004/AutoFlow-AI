# Customer enquiry workflow guide

## Component diagram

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

Classification, extraction and routing are rule-based in both provider modes. The default configuration uses deterministic local embeddings to find relevant workspace evidence in pgvector. Drafting runs in simulated mode by default. The optional Groq integration generates the actual response draft from structured facts and retrieved evidence. The UI labels live drafts and simulated recommendations. The workflow ends at internal approval.

## Workflow walkthrough

1. Sign in as a workspace operator, create the synthetic enquiry below, and select **Start workflow**.
2. Inspect the category, extracted invoice and amount, routing, cited policy, response checks, and provider label. The suggested priority and the assigned priority are separate fields.
3. Open the approval as an authorized reviewer and decide the exact draft version. Confirm the resulting enquiry status, audit event, and workspace report.

The verified live Billing run cited one relevant policy and omitted the optional refund timeline.

## Synthetic fixture

- Workspace: Northwind Support. Keep the policy corpus synthetic.
- Customer: Demo Customer, `demo-customer@example.test`.
- Subject: Duplicate payment on invoice INV-2026-1042.
- Message: I paid ₹5,000 for invoice INV-2026-1042 and the amount was deducted twice. Please investigate and explain what Billing needs to review my request.
- Policy: Billing reviews the invoice and payment records. A refund typically takes 5–7 business days after verification and approval.
- Expected: Billing classification and routing, High suggested priority, relevant scoped policy evidence, a draft with a clear review next step, and an internal approval checkpoint. Use the exact provider badge shown in the UI.

## Supported operations

AutoFlow AI supports enquiry creation, search, status changes, and history, workflow execution and step history, knowledge upload and indexing, internal review decisions and draft edits, workspace reports, audit search and CSV export, and workspace and personal settings. Enquiry deletion, standalone assistant editing, reports export, public account enrollment, password reset, outbound delivery, and financial actions are outside the current product scope. See the [feature inventory](OPERATIONS_GUIDE.md).


## Technical Architecture

### AI Workflow Architecture

LangGraph splits intake into deterministic classification, extraction and routing, tenant-scoped retrieval, optional Groq drafting, and validation. The hosted provider receives only the structured inputs and relevant evidence needed for drafting. The validator checks citations against the retrieved IDs and rejects unsafe claims. A run records the provider mode and agent outcomes. The Spring workflow worker leases jobs and retries transient failures within a fixed bound.

### Application Architecture & Security

React uses a same-origin Spring API protected by session authentication and CSRF. Membership and roles narrow access to a workspace, and PostgreSQL row-level security provides a second boundary. An approval is tied to the exact draft revision. The enquiry, decision history, activity event and reporting metrics reconcile against the database.
