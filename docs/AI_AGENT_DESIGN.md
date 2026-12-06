# AI agent design

Use a typed LangGraph StateGraph with bounded execution. A node has a narrow input/output schema and can use deterministic code where sufficient. Spring owns durable job status, approvals and external actions. A graph invocation ends with a recommendation. Human review runs as a durable Spring workflow.

The Phase 4 implementation uses deterministic classification, extraction, lexical retrieval, routing and validation. Generation supports a deterministic mock or a configured HTTPS drafting adapter. Spring passes a bounded tenant corpus and records step progress via authenticated lease-scoped callbacks. LangGraph conditionally skips drafting on detected instruction injection and keeps per-attempt graph state in memory. PostgreSQL stores the queue, attempt metadata, steps and result. A failed attempt retries from the beginning, up to three attempts per run. Vector indexing and formal approval decisions follow in a later phase.

```mermaid
flowchart TD
  Input[Validate run and template] --> Classify[Classify enquiry]
  Classify --> Extract[Extract typed facts]
  Extract --> Retrieve[Retrieve tenant knowledge]
  Retrieve --> Route[Suggest department or triage]
  Route --> Draft[Draft response with evidence]
  Draft --> Verify[Validate recommendation]
  Verify --> Result[Return recommendation or review flags]
```

| Node | Contract and decision |
|---|---|
| Input | Validate schema, bounded text and configuration version. Treat enquiry and retrieved passages as untrusted input. |
| Classifier | Choose an allowed template category or UNKNOWN. Return confidence and evidence spans. |
| Extractor | Map text to configured typed fields with offsets or explicit missing values. Validate dates, IDs and other formats against the source. |
| Retriever | Create a bounded query from category and relevant facts, embed it with the active profile and request tenant-scoped results from Spring. Return evidence IDs, scores and excerpts. |
| Router | Suggest an active department from the captured category-to-department rules. Unknown category, missing required facts or weak evidence can lead to manual triage. Java confirms membership-independent routing policy and active departments. |
| Drafter | Produce a proposed subject and body with evidence references. Ask for missing information or flag manual drafting when evidence is insufficient. Spring supplies the verified recipient. |
| Validator | Check schema, confidence and citation references, enforce output limits and flag unsupported claims for review. Return schema-valid results or a structured failure. |

Graph state contains run and attempt IDs, versions, normalized request, category, extracted fields, evidence, route candidate, draft, review flags and node timings. Each call has time and token budgets, fixed retriever capabilities and bounded top-k. The graph cannot execute user instructions as tools or access email, arbitrary URLs or the database. Delimit retrieved text and apply output checks. Restrict prompt visibility and keep raw inputs out of telemetry. Persist validated run results and the actual evidence references in Java. Begin with per-invocation transient graph state and retry from the start on transient failure. Repeated evaluation has no external side effects. Spring records returned evidence idempotently per leased attempt, accepts citations only from that attempt and commits results only while the lease is current.

Hosted draft failures persist a fixed diagnostic code. Authentication, request rejection, empty or malformed output, unexpected structure, truncation, schema errors, unsafe claims, and invalid citations fail without an automatic retry. Timeouts, rate limits, and provider outages use the existing bounded retry policy. The adapter logs HTTP status only. The draft validator logs a run identifier and a fixed safety reason. Provider response bodies, prompts, and authentication headers stay out of these diagnostics. A draft must pass safety and cite each retrieved evidence ID exactly once before its text can enter workflow step history.

## Providers and evaluation

In Phase 5, Spring retrieves ranked chunks before evaluation and authenticates its private indexing and query-embedding requests to FastAPI. The retrieval agent screens the ranked excerpts for suspicious instructions. Only returned evidence IDs can be cited. If there are no managed matches, the existing tenant seed policies remain available. Mock embeddings are deterministic hashed token vectors. The optional remote provider must supply 384-dimensional vectors and uses a separate profile per endpoint and model.

Use separate generation and embedding interfaces. The default mock needs no API key or paid service and uses deterministic category rules, typed fixture extraction and template-based drafting. Generate nonzero 384-dimensional normalized feature-hash embeddings using a stable hash for both seed content and queries. Keep mock and real embedding profiles separate. A profile change triggers a staged reindex before activation. Enable a real provider only after approval and configuration, with explicit data handling and cost limits.

Track classification precision/recall, extraction field accuracy, retrieval recall@k, citation validity, routing accuracy, review edit rate and per-node latency on synthetic labelled samples. Cover ambiguous requests, missing facts, injection attempts, unrelated chunks, tenant separation and transient outages in Pytest and contract tests. Treat reported confidence as a routing input rather than a calibrated probability until evaluated.

## Approval and delivery

Phase 6 creates the initial draft revision automatically when validation produces a review-ready workflow. An operator can save a replacement revision; approval, rejection and revision requests reference the exact version and revision. A reviewer must be different from the current draft author. Approval updates the enquiry and audit history. Delivery remains a later phase.

The simulated refund draft can include a business-day range when one consistent cited policy range explicitly requires verification and approval. Validation checks this conditional language before publishing supported billing guidance. Policy excerpts and generated wording remain review evidence.

A future delivery worker will revalidate the approved immutable snapshot before sending. A timeout after a possibly accepted delivery creates an uncertain state and blocks retry pending provider reconciliation.
