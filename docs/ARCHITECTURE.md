# System architecture

## Decisions

| Decision | Rationale |
|---|---|
| React SPA and Spring Boot modular monolith | One application boundary for business invariants and one transaction manager. Organize modules around capabilities so they can evolve independently. |
| Separate FastAPI and LangGraph service | Python owns model and orchestration dependencies. Spring retains the authority to approve, route, persist and deliver. The service can scale with inference demand. |
| PostgreSQL with pgvector | Relational records, tenant policies and evidence share one consistency boundary. Start with exact tenant-filtered search and measure before introducing an approximate index. |
| PostgreSQL-backed outbox | Application state and durable work commit atomically. A polling worker provides a broker-free first release with explicit leases, backoff and duplicate handling. |
| Same-origin browser and server-side sessions | An opaque cookie keeps authentication tokens out of browser JavaScript. Spring Security validates CSRF and checks current tenant membership on each request. |
| Declarative workflow templates | Published versions define allowed categories, extraction schemas, routing rules and reviewer eligibility. Human approval of external communications is a platform invariant. Java validates and snapshots configuration. Template authors select supported capabilities without uploading executable code. |

```mermaid
flowchart LR
  UI[React landing page and workspace] --> API[Spring REST API]
  API --> DB[(PostgreSQL and pgvector)]
  Worker[Spring background workers] --> DB
  Worker --> AI[FastAPI and LangGraph]
  AI -->|Agent progress callback| API
  Worker -.->|Future approved snapshot| Mail[Mail sink or email provider]
```

Spring runs API and workers in one deployment initially. Workers claim queued work in short transactions with leases and fencing tokens, perform network I/O outside transactions, and conditionally commit results. A worker atomically claims a job through a dedicated database function that returns the tenant ID, job ID and lease token. Subsequent business operations use tenant-scoped transactions. Enquiry, AI run and delivery status are distinct so analytics can distinguish model failures, review outcomes and delivery failures.

Serve the SPA and API behind one origin. Compose runs PostgreSQL, Spring, FastAPI and the frontend with an Nginx API proxy. The frontend and backend debugging ports bind to loopback. Native frontend development uses the Vite proxy. The local mail sink is planned for a separately approved delivery phase. Use separate liveness/readiness checks, structured redacted logs, correlation IDs across jobs, and metrics for queue age, AI latency, review time and delivery outcomes. Use encrypted transport outside local development. Use UTC timestamps and render in the user's timezone.

Phase 6 creates a pending review in the same transaction as an eligible workflow completion. The approval service owns draft revisions and reviewer decisions. Every mutation verifies tenant membership, locks the enquiry before the review, and checks the exact revision and state. Approval records authorize draft content for review purposes. Connecting approval to action execution requires a later phase.

Phase 5 adds a separate document indexing schedule and a fenced PostgreSQL document queue. The authenticated worker sends bounded file bytes to FastAPI for extraction, chunking and embeddings, then writes chunks in one transaction. Spring obtains a query embedding for the active profile and ranks current tenant chunks using exact cosine similarity and PostgreSQL full-text search. The workflow passes the matched chunk IDs, source captions and excerpts to LangGraph as untrusted evidence, with seeded Phase 4 policy fallback when managed retrieval returns no hit.

Spring uses feature packages with domain, application, inbound HTTP and outbound adapters where useful. Dependencies point inward. Frontend features own screens and API clients and share accessible primitives and design tokens. The public landing page includes a clear product explanation and sign-in. The authenticated workspace prioritizes the enquiry inbox, review queue, workflow history and analytics. Use responsive navigation, semantic form errors, visible focus and keyboard-operable controls.

## Extension points

The enquiry module is the first intake adapter. Future HR, finance, document processing and compliance modules will own their intake payloads, record access rules and domain integrations. They can reuse typed classification and extraction, evidence retrieval, deterministic routing, versioned configuration, review, delivery and audit. Document ingestion and finance or HR connectors require dedicated adapters. Sensitive internal domains can add access criteria to retrieval before enabling their knowledge collections. Keep the first schema enquiry-specific until a second workflow establishes the shared case contract.

## Proposed repository structure

```text
AutoFlow-AI/
  frontend/                 React, TypeScript, Vite, Tailwind
    src/{app,features,shared}/
  backend/
    mvnw, mvnw.cmd, .mvn/wrapper/, pom.xml
    src/main/java/.../{identity,organization,enquiry,knowledge,workflow,approval,notification,analytics,audit}/
    src/main/resources/db/migration/
    src/test/
  ai-service/
    pyproject.toml
    app/{api,graph,providers,schemas}/
    tests/
  docs/
  compose.yaml
  .env.example
  README.md
  AGENTS.md
```

## Windows verification and dependency baseline

The PowerShell working directory and Git top level both resolved to `C:/Users/Lenovo/OneDrive/Desktop/AutoFlow-AI`. Git 2.52.0.windows.1 reported a valid worktree on unborn branch `main`. The Phase 2 scope check found an empty index and only AutoFlow AI files in the worktree listing.

| Area | Local observation and planning selection |
|---|---|
| JVM | Java and javac 25.0.1. Spring Boot 4.2.x supports Java 25. Use Spring Security 7, JUnit 6 and Mockito 5 from the Boot BOM. [Managed dependencies](https://docs.spring.io/spring-boot/appendix/dependency-versions/coordinates.html) Use springdoc-openapi 3.2.1 for Boot 4.2.x. [Spring Boot requirements](https://docs.spring.io/spring-boot/system-requirements.html) · [springdoc compatibility matrix](https://springdoc.org/index.html#what-is-the-compatibility-matrix-of-springdoc-openapi-with-spring-boot) |
| Maven | Global Maven was absent from PATH. Use Maven 3.9.16 via Apache's script-only Wrapper distribution with a verified SHA-256, checked-in Windows and Unix launchers and wrapper properties. Bootstrap from the official wrapper distribution without installing Maven globally. [Maven history](https://maven.apache.org/docs/history.html) · [Maven Wrapper](https://maven.apache.org/tools/wrapper/) |
| Browser stack | Node.js 24.12.0 and npm 11.6.2. Use React 19, TypeScript 7, Vite 8 with React plugin 6, and matching Tailwind CSS and Vite plugin 4.3.x releases. [Official React TypeScript template](https://github.com/vitejs/vite/blob/main/packages/create-vite/template-react-ts/package.json) · [Tailwind Vite 8 support](https://github.com/tailwindlabs/tailwindcss/releases/tag/v4.2.2) Run TypeScript checking separately from the Vite build. [Vite 8 release](https://vite.dev/blog/announcing-vite8.html) · [Vite features](https://vite.dev/guide/features) · [Tailwind Vite setup](https://tailwindcss.com/docs/installation/using-vite) |
| AI stack | Python 3.13.9. Start resolution with FastAPI 0.165.0, Pydantic 2.14.4, LangGraph 1.2.24 and Pytest 9.2.0. Publisher metadata declares Python 3.13 support for each. [Pydantic metadata](https://pypi.org/project/pydantic/) [FastAPI](https://pypi.org/project/fastapi/) · [LangGraph](https://pypi.org/project/langgraph/) · [Pytest](https://pypi.org/project/pytest/) |
| Infrastructure | Docker CLI and engine 29.9.2, Compose 5.6.1. A read-only engine check confirmed Linux x86-64 connectivity. Initial database image candidate is `pgvector/pgvector:0.8.7-pg17-bookworm`. [pgvector Docker tags](https://github.com/pgvector/pgvector#docker) |

Phase 2 pins Spring Boot 4.2.0, Vite 8.3.5, React 19.3.1, TypeScript 7.0.2 and Tailwind 4.3.3. The frontend and FastAPI dependencies have workspace lockfiles. Spring dependencies use the pinned Boot BOM. The FastAPI mock runs without LangGraph, which enters with the orchestration work in Phase 4. The README contains the Windows build and Compose commands.
