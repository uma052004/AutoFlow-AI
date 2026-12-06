# AutoFlow AI

AutoFlow AI is a tenant-scoped customer enquiry workflow application. It classifies enquiries, recommends routing, retrieves supporting policies, and prepares suggested responses for human review. The implemented workflow ends with the review decision.

The workspace includes review queues, draft revisions, tenant-scoped activity logs, reporting and administrative settings. PostgreSQL stores documents, chunks, runs, cited evidence and review records. A synthetic Billing workflow has been verified end to end with live Groq drafting.

## What it solves

- Standardizes enquiry intake and recommends an owner using the enquiry's category and workspace routing rules.
- Brings supporting policies and source citations into the review screen so reviewers can verify suggested responses.
- Records the exact draft version, reviewer decision, and activity trail so operators can trace a case from intake to approval.

## Architecture and stack

```mermaid
flowchart LR
    Browser["React · TypeScript · Vite · Tailwind"] -->|Same-origin API| Spring["Spring Boot · Spring Security"]
    Spring -->|Tenant-scoped queries| DB[("PostgreSQL · pgvector")]
    Spring -->|Leased work · private API| AI["FastAPI · LangGraph"]
    AI -. "Optional live draft" .-> Groq["Groq"]
    Spring --> Review["Versioned approval · audit · reports"]
```

Java 25 and the Maven Wrapper build the Spring service. The frontend uses Node.js 24, and the workflow service uses Python 3.13. Docker Compose runs the services locally, and Flyway manages database changes. Spring Security enforces session authentication and CSRF. Workspace membership and roles authorize operations, and PostgreSQL row-level security provides an additional tenant boundary. Production uses a same-origin HTTPS proxy with private application and database networks.

| Module | What to demonstrate |
| --- | --- |
| Overview | Workspace enquiry totals, status breakdown and recent activity |
| Customer Enquiries | Create, search, filter and review enquiry history |
| Assistants and Workflows | Follow classification, routing, retrieval, draft generation and validation |
| Knowledge Base | Upload, index and test retrieval against workspace documents |
| Approvals | Review, revise, approve or reject a versioned draft |
| Reports & Insights | Filter workspace metrics by date range |
| Activity Logs | Inspect audit details, search and export CSV |
| Settings | Manage permitted workspace settings, memberships, departments and personal timezone |

See the [two-minute walkthrough and screenshot instructions](docs/PORTFOLIO_DEMO.md). The [production runbook](docs/DEPLOYMENT_RUNBOOK.md) covers HTTPS, backups and credential handling.

## Start locally in PowerShell

Run from the AutoFlow-AI root with Docker Desktop using Linux containers. This creates independent local credentials if absent and waits for all four services to become healthy.

```powershell
if (!(Test-Path -LiteralPath .env)) {
    $settings = foreach ($name in 'POSTGRES_PASSWORD', 'DB_OWNER_PASSWORD', 'DB_APP_PASSWORD', 'DEMO_PASSWORD', 'AI_INTERNAL_TOKEN') {
        $name + '=' + [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24)).ToLowerInvariant()
    }
    Set-Content -LiteralPath .env -Value $settings -Encoding ascii
}
if (!(Select-String -LiteralPath .env -Pattern '^AI_INTERNAL_TOKEN=.+' -Quiet)) {
    $token = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).ToLowerInvariant()
    Add-Content -LiteralPath .env -Value ('AI_INTERNAL_TOKEN=' + $token)
}
$env:AI_PROVIDER = 'mock'
$env:AI_EMBEDDING_PROVIDER = 'mock'
docker compose up --build -d --wait
```

| Local entry point | URL |
|---|---|
| Frontend | http://localhost:5173 |
| Workspace chooser and dashboard entry | http://localhost:5173/workspace |
| Spring backend readiness | http://localhost:8080/actuator/health/readiness |
| Swagger UI | http://localhost:8080/swagger-ui/index.html |
| OpenAPI JSON | http://localhost:8080/v3/api-docs |

Open the workspace entry, sign in, and select an organization. Use `operator@example.test` to create and manage Northwind Support enquiries and `northwind-reviewer@example.test` to review Northwind drafts. The Harbor Services approver is `reviewer@example.test`. The built-in accounts use the local `DEMO_PASSWORD` from `.env`. Each organization starts with five labeled synthetic enquiries. Workspace switching lists memberships for the signed-in account.

The AI and database services are available within the Compose network. Existing PostgreSQL volumes retain their original credentials and Flyway applies the enquiry migration in place. The smoke test creates a labeled `[Smoke]` enquiry in Northwind.

## Run the AI workflow

1. Open [the workspace](http://localhost:5173/workspace) and choose Northwind Support as `operator@example.test`.
2. Open the duplicate-payment enquiry or create it using the subject and message below.
3. Select **Start workflow**. Inspect the suggested priority, extracted facts, retrieved policy, draft and response checks. **Assistants** and **Workflows** show tenant-scoped execution history.

> **Duplicate payment deducted from my account.**
>
> Hello, I paid ₹5,000 for invoice INV-2026-1042, but the amount was deducted twice from my account. Please investigate this issue and refund the duplicate payment as soon as possible.

The mock selects Billing and suggests High priority. A complete policy-backed result moves to Awaiting approval and creates a pending review. Missing details or suspicious instructions go to manual triage.

The default provider is `mock`, with deterministic agents and zero paid calls. With separate approval for data transfer and costs, set `AI_PROVIDER=llm`, `AI_LLM_ENDPOINT` to the HTTPS chat-completions endpoint, `AI_LLM_MODEL` and `AI_LLM_API_KEY` in the ignored `.env`. Remove any PowerShell `AI_PROVIDER` override before enabling it. The adapter uses the configured provider only for drafting from structured facts and policy excerpts. Customer name and email stay local, while invoice references and amounts can be included in the outbound facts. The interface labels the provider and every draft requires human review.

```powershell
pwsh -NoProfile -File .\scripts\Test-AiWorkflow.ps1
# Optional recovery check briefly stops and restores only the local AI container.
pwsh -NoProfile -File .\scripts\Test-AiWorkflow.ps1 -VerifyRetries
```

## Knowledge Base

Run the stack in local simulated mode from the repository root:

```powershell
$env:AI_PROVIDER = 'mock'
$env:AI_EMBEDDING_PROVIDER = 'mock'
docker compose up --build -d --wait
Start-Process 'http://localhost:5173/workspace'
```

1. Sign in as `operator@example.test`, select **Northwind Support**, and open **Knowledge Base**.
2. Select **Create document**, enter a title, Billing category and Policy kind, then add text about duplicate invoice payments and refund eligibility. Save and wait for **Ready**. To verify upload, use **Upload document** with a UTF-8 TXT or Markdown file, or an unencrypted PDF containing selectable text.
3. Select the title to preview the extracted text, chunk count and **Simulated embeddings** label. Use **Edit** or **Reprocess** to verify a new index. Use **Delete** and confirm to remove the document from current retrieval.
4. In **Test retrieval**, search for a distinctive phrase in the document and inspect its source and chunk reference. Open a new matching enquiry and use **Start workflow** to see the cited chunk in the workflow results. Search a deliberately unrelated phrase to check the empty result.
5. Sign in as `reviewer@example.test` and select **Harbor Services**. Its Knowledge Base shows only Harbor documents and offers read-only access.

Defaults are a 2 MB upload limit, 40 PDF pages, 80,000 extracted characters, 700-character chunks and 100-character overlap in the UI. PDFs require selectable text. Retrieval combines exact pgvector cosine similarity with full-text matches and reports the active embedding profile. The mock uses hashed tokens, so it is suitable for reproducible testing and has limited paraphrase recall. Metadata lists are capped at 100 documents. Source bytes are stored in PostgreSQL. Deleted content stops appearing in current search. Historic runs retain snapshots of cited excerpts.

For a separately approved external embedding provider, configure `AI_EMBEDDING_PROVIDER=remote`, HTTPS `AI_EMBEDDING_ENDPOINT`, `AI_EMBEDDING_MODEL`, and `AI_EMBEDDING_API_KEY` in the ignored `.env`. Clear any shell override and reprocess documents to populate the new profile. The provider receives query and chunk text and must return 384 dimensions. Workflow top-K and threshold are configurable with `KNOWLEDGE_TOP_K` and `KNOWLEDGE_THRESHOLD`.

```powershell
pwsh -NoProfile -File .\scripts\Test-KnowledgeBase.ps1
```

The **Connectivity failure** enquiry created by `Test-AiWorkflow.ps1 -VerifyRetries` is intentional. That test briefly stops the local AI container, verifies the three-attempt cutoff, and restarts the container in its cleanup block. A failed run for that test enquiry is the expected result.

## Human review

From the repository root, start the stack in simulated mode:

```powershell
$env:AI_PROVIDER = 'mock'
$env:AI_EMBEDDING_PROVIDER = 'mock'
docker compose up --build -d --wait
Start-Process 'http://localhost:5173/workspace'
```

1. Sign in as `operator@example.test` and select **Northwind Support**. Create a fresh duplicate-payment enquiry using the example above and choose **Start workflow**. Open **Approvals** or select **Open approval** on the enquiry.
2. In **Pending**, open the review and inspect the original enquiry, exact draft recipient, body, extracted information and sources. The synthetic refund policy supports a conditional 5–7 business-day processing estimate. An uploaded policy can supply a different range or no estimate, depending on retrieved evidence.
3. Sign out and sign in as `northwind-reviewer@example.test`, using the same local `DEMO_PASSWORD`. Select **Request revision**, enter a comment and confirm. Verify the revision-requested tab and the enquiry's Pending status.
4. Return as the operator, open the review, choose **Edit draft** and save. Verify that both revisions are kept and the case returns to Awaiting approval. Sign back in as the Northwind reviewer, approve the exact new revision, and verify the **Approved** tab and decision timestamp.
5. On a separate pending review, verify **Reject** with a required comment. Sign in as `reviewer@example.test` to verify isolation in **Harbor Services**.

Editors cannot decide their own revision. The same version cannot be decided twice. Approved and rejected reviews are closed. A revision request returns the enquiry to Pending, and saving a replacement returns it to Awaiting approval. Approval records the review decision only. Original workflow evidence stays unchanged when an operator edits the draft.

Swagger lists the four approval endpoints under **Approvals**. The integration script creates synthetic workflow enquiries and tests role checks, CSRF, tenant isolation and a concurrent decision race:

```powershell
pwsh -NoProfile -File .\scripts\Test-Approvals.ps1
```

## Rotate exposed local credentials

Use the approved maintenance procedure to back up the database, rotate the actual PostgreSQL role passwords, update the ignored environment file and recreate the affected services with the existing volume. [Credential rotation runbook](docs/DEPLOYMENT_RUNBOOK.md#local-credential-rotation)

## Native verification

The functional checkpoint recorded 128 passed checks. The latest full automated checkpoint passed 50 Python, 22 Java and 4 frontend tests. A separate live Groq run passed nine browser checks, including policy citation, safety validation, reviewer approval and PostgreSQL persistence.

```powershell
Push-Location frontend
npm.cmd ci --cache .npm-cache
npm.cmd run build
node --experimental-transform-types --test tests/workspace-api.test.mjs
Pop-Location

Push-Location backend
$env:MAVEN_USER_HOME = Join-Path $PWD '.maven-cache'
.\mvnw.cmd '-Dmaven.repo.local=.maven-cache/repository' verify
Pop-Location

Push-Location ai-service
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install --no-cache-dir -r requirements.lock
.\.venv\Scripts\python.exe -m pytest
Pop-Location
```

## Design documents

- [Portfolio guide, live provider setup and deployment checklist](docs/PORTFOLIO_READINESS.md)
- [Architecture diagram, résumé description and two-minute demonstration](docs/PORTFOLIO_DEMO.md)
- [Production Compose and credential rotation runbook](docs/DEPLOYMENT_RUNBOOK.md)

| Document | Scope |
|---|---|
| [Requirements](docs/REQUIREMENTS.md) | Product scope, tenant roles, quality targets and acceptance criteria |
| [Architecture](docs/ARCHITECTURE.md) | Service boundaries, proposed repository structure and Windows compatibility |
| [Database design](docs/DATABASE_DESIGN.md) | Logical schema, tenant policies, vector search and transaction rules |
| [API design](docs/API_DESIGN.md) | REST operations, security, state changes and AI contracts |
| [AI agent design](docs/AI_AGENT_DESIGN.md) | LangGraph nodes, evidence, mock provider and fallback behavior |
| [Development roadmap](docs/DEVELOPMENT_ROADMAP.md) | Implementation order, verification gates and risks |

## Interview walkthrough

Classification, extraction and routing use deterministic rules in both drafting modes. The demo uses simulated local embeddings for reproducible retrieval. Live mode sends structured facts and retrieved evidence to Groq when drafting. The [portfolio walkthrough](docs/PORTFOLIO_DEMO.md) explains how to demonstrate each component and verify the provider badge.

Current limitations include no enquiry deletion, public registration, password reset, reports export, external message delivery or refund execution. Uploaded PDFs require selectable text and simulated embeddings have limited paraphrase recall. The verified live demo covers one synthetic Billing scenario. See the [portfolio readiness guide](docs/PORTFOLIO_READINESS.md) for the release gates.
