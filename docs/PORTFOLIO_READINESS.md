# AutoFlow AI portfolio and deployment guide

## What to demonstrate

Use the [local PowerShell setup](../README.md#start-locally-in-powershell) and synthetic records. Create a customer enquiry as the workspace operator, start its workflow, inspect the policy citations and suggested response, then switch to an authorized reviewer to record a decision. Show the resulting status, Activity Logs, and Reports & Insights. The verified workflow ends at the review decision.

| Area | Current behavior |
|---|---|
| Overview and Reports & Insights | Workspace KPIs, UTC date filters, and a keyboard-operable daily chart and table. Reports have no export. |
| Customer Enquiries | Create, view, search, filter, and make permitted status changes. General field editing and deletion are unavailable. |
| Assistants and Workflows | Review supported steps, evidence, suggested routing and priority, bounded retries, and manual triage. Assistant configuration is unavailable. |
| Knowledge Base | Upload, edit, reprocess, delete, and retrieve tenant-scoped documents. |
| Approvals | Review draft revisions, approve, reject, or request revision. External delivery remains outside the implemented flow. |
| Activity Logs and Settings | Auditor-only detail, filters and CSV export. Workspace administration and a personal timezone preference. |

The React/Vite client calls Spring through a same-origin Nginx proxy. Spring owns sessions, tenant authorization, business writes, job leasing, approvals, and audit records. The private FastAPI/LangGraph service processes the workflow and reports progress over authenticated internal calls. PostgreSQL 17 and pgvector store tenant-scoped enquiry, workflow, knowledge, approval, and activity records. See the [architecture](ARCHITECTURE.md) and [API design](API_DESIGN.md) for boundary and contract details.

## Provider modes

- `AI_PROVIDER=mock` uses deterministic suggested replies in the full workflow. `AI_PROVIDER=llm` selects the generic HTTPS OpenAI-compatible chat completions adapter. The adapter expects bearer authentication, JSON object mode, and a validated draft containing subject, body and citation IDs. There are no vendor-specific drafting adapters.
- Classification, extraction, and routing use application rules in both modes. They operate on real enquiry inputs and do not call a model. Spring performs tenant-scoped retrieval and passes evidence to the workflow. The external drafting provider receives structured facts and excerpts. The raw enquiry and direct customer name and email fields are excluded, but derived facts and policy excerpts can still contain sensitive content. Use synthetic inputs and documents for a portfolio run.
- `AI_EMBEDDING_PROVIDER=mock` uses deterministic local vectors with the existing retrieval pipeline. Optional hosted embeddings use a separate OpenAI-compatible request with `AI_EMBEDDING_PROVIDER=remote`, `AI_EMBEDDING_ENDPOINT`, `AI_EMBEDDING_MODEL`, and `AI_EMBEDDING_API_KEY`. The endpoint must accept the requested 384 dimensions and return valid vectors. Reindex a synthetic corpus in the selected profile before comparing retrieval results. Keep local embeddings for the first live drafting run.
- Successful live drafts are labeled **AI-generated draft**. Simulated workflow results are labeled **Simulated recommendations**. A run that skips drafting produces no live draft. Switching back to simulated mode is explicit. A failed live request is surfaced as a failure.

### First live drafting check

Groq's `openai/gpt-oss-20b` is documented for the free plan and supports JSON object mode on the existing chat API. The authenticated catalog check listed the model. Confirm Free plan access and limits before sending an inference request. [Compatibility](https://console.groq.com/docs/openai) · [JSON mode support](https://console.groq.com/docs/tool-use/overview) · [Free plan limits](https://console.groq.com/docs/rate-limits)

Create a Groq project key after confirming that the account is on the intended free plan or that charges have been approved. Put the key into your ignored local `.env` using an editor. The placeholder below represents the value you enter locally.

```dotenv
AI_PROVIDER=llm
AI_LLM_ENDPOINT=https://api.groq.com/openai/v1/chat/completions
AI_LLM_MODEL=openai/gpt-oss-20b
AI_LLM_API_KEY=<your Groq project key>
AI_EMBEDDING_PROVIDER=mock
```

Once you authorize the outbound test, recreate only the AI service with fresh environment settings. PowerShell environment overrides can take precedence over `.env`.

```powershell
Remove-Item Env:AI_PROVIDER,Env:AI_EMBEDDING_PROVIDER -ErrorAction SilentlyContinue
docker compose up -d --no-deps --force-recreate --wait ai
```

Use a local demo workspace containing only synthetic knowledge. With the rebuilt frontend preview running on port 4173, the browser smoke test creates one synthetic enquiry and checks the live draft, citations, internal approval, PostgreSQL and reporting.

```powershell
node scripts/Test-BusinessWorkflowBrowser.mjs --live-groq
```

The live test checks the container configuration before creating the enquiry. If the run fails, review the fixed diagnostic code before requesting another run. To return to simulation, set `AI_PROVIDER=mock` and recreate the AI service again.

The controlled Groq verification completed one synthetic Billing enquiry in one attempt. All six workflow steps passed. The draft cited one indexed workspace policy and passed safety checks. A demo reviewer approved the exact draft in the browser. PostgreSQL, Activity Logs, Overview, and Reports & Insights agreed with the application. Reliability across enquiry types and under production load remains unverified.

## Priority behavior

The enquiry create form submits the assigned priority and Spring stores it on the enquiry. LangGraph separately computes a suggested priority and Spring stores that suggestion in the workflow result. Workflow completion updates enquiry category and status. Assigned priority remains as entered. The browser checkpoint confirmed a High recommendation and Normal assignment. The detail view calls these **Suggested priority** and **Assigned priority**. Automatically applying a recommendation would be a separate business rule requiring approval and audit semantics.

## Production release gates

| Area | Required production verification |
|---|---|
| HTTPS and cookies | Terminate TLS at a public ingress, redirect HTTP, trust forwarded headers only from the ingress, and verify actual `Secure`, `HttpOnly`, and `SameSite` session attributes. Local Compose sets `SESSION_COOKIE_SECURE=false` for loopback HTTP. Set it to `true` in the production configuration. |
| CORS and CSRF | Serve the UI and `/api` on one origin. Retain Spring CSRF protection across sign-in and state-changing requests. Keep the internal callback off public ingress and verify its service token. A split origin would require an explicit CORS and credential policy. |
| Images and networking | The separate production manifest exposes only Caddy, keeps private services on dedicated networks, and sets restart policies. Verify release image digests, host resource usage and public certificate issuance on the approved host. |
| Secrets and demo identities | Supply credentials through the deployment platform, with independent database, service-token, and provider credentials. Verify `.env` exclusions and log redaction. Keep synthetic demos separate from production. The base Compose file requires `DEMO_PASSWORD`; a production manifest must omit demo seeding. An empty password skips startup seeding but leaves any demo users already in that database. |
| Database and migrations | Keep PostgreSQL/private connectivity and least-privileged application roles with RLS. For remote PostgreSQL use verified TLS and check `vector` availability. Rehearse V1–V8 on staging and a restored backup, preserving owner/runtime grants. Plan how Flyway receives migration privileges without granting ownership to the runtime role. Confirm restore before release. |
| Health and errors | Monitor the UI, backend readiness, DB connectivity, job lag, and AI liveness independently. AI readiness currently reports process health. Verify provider usability with an authorized synthetic workflow. Preserve safe client errors, correlation IDs, and redacted logs. |
| Rate and cost controls | The current login limiter is process-local. Apply ingress limits and add shared enforcement before scaling. Review per-tenant run quotas and monitoring, use provider project limits, and verify bounded retries for 429 and outages. The app does not enforce a tenant spend budget. |

## Hosting comparison

Prices are planning estimates as of 6 December 2026. Confirm region, taxes, IPv4, domain, backups, and provider costs before ordering. Start with a 2 vCPU, 4 GiB VM for the single-host deployment and measure the synthetic workload before sizing a longer-lived service.

| Option | Monthly base and capacity | Database, HTTPS and storage | Demo fit |
| --- | --- | --- | --- |
| Hetzner Cloud CX23 in Germany or Finland | About €5.49 before VAT and IPv4. 2 shared vCPU, 4 GB RAM and 40 GB disk. | Existing Compose uses PostgreSQL 17 with pgvector, a named volume and Caddy HTTPS. Arrange off-host backups. | Lowest-cost direct fit among the paid VM options reviewed. No application sleep on a running VM. Manage OS updates, certificates and backups. [Plan specs](https://www.hetzner.com/cloud/cost-optimized/) · [Price change](https://docs.hetzner.com/general/infrastructure-and-availability/price-adjustment/) |
| DigitalOcean Basic | US$24 for 2 vCPU, 4 GiB RAM and 80 GiB disk. About US$39 combined if adding entry-level managed PostgreSQL at US$15. | Self-hosted PostgreSQL uses the existing profile. Managed PostgreSQL supports pgvector and needs a separate private TLS connection configuration. Caddy handles HTTPS. | Direct fit on one VM, with an optional managed DB for less database maintenance. No platform sleep on the VM. [VM pricing](https://www.digitalocean.com/pricing/droplets) · [DB pricing](https://docs.digitalocean.com/products/databases/postgresql/details/pricing/) · [pgvector](https://docs.digitalocean.com/products/vector-databases/postgresql/how-to/enable-pgvector/) |
| Oracle Cloud Always Free Ampere A1 | US$0 within Always Free limits. Published allowance equivalent to 2 OCPU and 12 GB, plus up to 200 GB eligible block storage. | Self-host PostgreSQL and pgvector, use Caddy HTTPS, and independently back up the volume. Validate ARM64 image builds. | Possible zero-cost option if capacity is available. Idle reclamation and ARM validation make it less predictable for scheduled demos. [Always Free resources](https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm) |
| Render | US$0 for eligible free services. Free web compute has 512 MB. A durable private topology needs separate paid service and database quotes. | Managed HTTPS and PostgreSQL with pgvector. Free databases expire after 30 days. Free web services sleep when idle. | Suitable for a static portfolio page. A complete app deployment needs a platform-specific private networking and routing setup and more memory for the JVM. [Free limits](https://render.com/docs/free) · [Compute plans](https://render.com/docs/compute-plans) · [pgvector](https://render.com/docs/postgresql-extensions) |

For a scheduled portfolio demonstration, choose the Hetzner VM if the region and final quote are acceptable. Start with a fresh synthetic database and keep hosted drafting disabled until the HTTPS and secret checks pass. The [deployment runbook](DEPLOYMENT_RUNBOOK.md) contains the exact Compose commands and production gates.

## Verified evidence

The functional checkpoint recorded 128 passed checks and four unsupported operations. A later controlled Groq run passed nine browser checks and verified live drafting, policy citation, safety validation, approval and PostgreSQL persistence. Public deployment and production workload validation remain pending.
