# Render Free evaluation deployment

Use the existing Neon PostgreSQL 17 database for persistence. Render Free web services do not accept private network traffic, and Render does not offer a Free private service. The existing multi-service Docker Compose stack therefore cannot be deployed as separate Free Render services while keeping Spring Boot and FastAPI private.

## Single-service design

`infra/render/Dockerfile` packages the existing frontend, Spring Boot JAR and FastAPI service into one non-root Linux container. Nginx binds Render's `PORT`, serves the frontend and proxies `/api/` on the same origin. Spring Boot and FastAPI bind to loopback. `/healthz` reflects application readiness after FastAPI starts and Flyway completes. Routine probes avoid a database round trip. Swagger, Actuator and workflow callback routes stay private. Render terminates HTTPS and Spring enforces secure session cookies and CSRF.

Enter these runtime secrets in Render:

| Variable | Value to supply |
| --- | --- |
| `DB_URL` | Existing direct JDBC URL with `sslmode=verify-full` and `sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory`. Use a URL without embedded credentials. |
| `DB_OWNER_PASSWORD` | Existing Neon migration role password for `autoflow_owner`. |
| `DB_APP_PASSWORD` | Separate restricted runtime role password for `autoflow_app`. |
| `AI_INTERNAL_TOKEN` | Dedicated random token of at least 32 characters. The Blueprint can generate it. |

The startup script fixes the two database role names, disables demo provisioning and uses mocked drafting and embeddings by default. The Docker build excludes environment files, secrets, caches and database exports. Keep `AI_PROVIDER=mock` and `AI_EMBEDDING_PROVIDER=mock` for public evaluation. The live Groq adapter remains available through server-side configuration.

## Render dashboard settings

After deployment approval, create a **Web Service** named `autoflow-ai` linked to `uma052004/AutoFlow-AI`. Select the approved `main` revision, **Docker**, **Singapore**, and **Free**. Leave **Root Directory** blank, set the Docker build context to the repository root, use `infra/render/Dockerfile` as the Dockerfile path, set **Health Check Path** to `/healthz`, and set **Auto-Deploy** to **Off**. Leave **Docker Command** blank so the image entrypoint runs. Render supplies `PORT` (default `10000`). Add the four runtime settings above and set `AI_PROVIDER=mock` and `AI_EMBEDDING_PROVIDER=mock`. Use the existing Neon database with no Render database or disk. The equivalent `render.yaml` configures one Free web service and no data resources.

Render grants 750 Free instance-hours per workspace each month. Without a payment method, exceeding included bandwidth suspends Free services, and exceeding included build minutes disables new builds for the rest of the month. Render can also suspend a Free service that generates unusually high public outbound traffic, including external database traffic. Check workspace eligibility and usage before provisioning. [Render Free limits](https://render.com/docs/free) · [Port binding](https://render.com/docs/web-services#port-binding)

Use individually provisioned, verified accounts with the minimum workspace roles. Invite only intended evaluators, keep the workspaces synthetic, and retain distinct reviewer and operator identities. The landing page is public. Authenticated workspace access uses the existing membership checks. Disable temporary test identities and leave live drafting disabled before sharing access.

## Resource controls

The image uses one Uvicorn worker, a JVM with a 160 MiB heap cap and Serial GC, and a JDBC pool with a maximum of four connections and no minimum idle connections. Workers poll normally after startup or API activity. After two quiet minutes their database claim frequency falls to one attempt per worker every six minutes. Normal polling resumes when an API request arrives or a job is claimed. Leases and the existing attempt limits govern recovery after restarts.

## Release gates

1. Build the single-service image and test it under Render Free's memory and CPU constraints. Confirm that the JVM, Python process and proxy can start together and recover after restart. Tune limits only after measuring startup and workload memory.
2. Validate that HTTPS routing, CSRF, private paths, token authentication, startup migrations and tenant isolation work in the packaged image. Use a dedicated synthetic evaluation dataset and replace or disable test accounts before opening access.
3. After deployment approval, create a single Free Docker web service in the closest available region to Neon Singapore. Configure the image, readiness endpoint, environment variables and public domain in Render. Verify the same-origin workflow from a browser.
4. Test cold start and queued workflow recovery. Render Free services can sleep when idle and may be suspended for unusually high service-initiated traffic. Database polling and background work do not guarantee continuous service. Keep this profile for evaluation and use a topology with private services and measured capacity for longer-lived production workloads.

The Docker image and Blueprint are local deployment artifacts. Render provisioning and platform cold-start behavior require a separate validation after approval.

## Local capacity observations

The rehearsal used Docker's 0.1 CPU quota, a 512,000,000-byte memory limit and no swap. Under this cap, the initial image missed startup readiness. The second attempt served the landing page but missed a four-minute readiness window. At that point cgroup peak memory was 307,499,008 bytes, it had consumed 23.66 CPU seconds, and it recorded zero OOM events. The backend subsequently failed with SQLSTATE `08006` when the remote TLS peer closed the handshake during Flyway startup. A diagnostic run reached readiness in 71.6 seconds at 0.5 CPU and the same memory limit. The local diagnostic quota is outside the Free plan.

The four-minute measurement is a historical local target. Render's deployment and idle wake-up behavior are evaluated separately. The focused interrupted-job recovery and reauthentication check now passes locally at the Free limits. This supports a controlled synthetic evaluation after approval.

The final image passed the synthetic HTTP workflow at 0.5 CPU and the same memory limit, with 71.1 seconds to initial readiness and 280,522,752 bytes peak before restart. An interrupted leased workflow resumed on attempt two after a 56.2-second diagnostic restart. The previous approval persisted, the old session was invalid, and Neon remained the only database used by the test image. No OOM events occurred. These diagnostic results do not clear the Free-tier cold-start gate.

## Startup investigation

The Java 25 image extracts the Spring Boot executable and records an AOT cache in a network-disabled training layer. Flyway is disabled for that training process only. Production startup retains migration history validation, separate owner and runtime credentials, verified TLS, and two bounded Flyway connection retries. FastAPI defers importing the PDF parser until a PDF is indexed. LangGraph remains loaded before the AI readiness check so the first workflow does not inherit its import cost.

A migration-only release step was considered. It would move schema writes out of the web service, but the web service would still need an authenticated, schema-version-aware readiness check. The connection-only probe reproduced a failure without Flyway, so moving migration execution alone does not address the observed transport failure. The existing validation remains enabled.

To reproduce three fresh app-container starts, build the image as `autoflow-render:free-candidate` and run `pwsh -NoProfile -File scripts/Measure-RenderColdStart.ps1`. It uses the existing ignored Neon configuration, binds only to loopback and applies identical CPU, memory and swap controls. The trials use the same Neon endpoint. Their database compute state is not independently controlled.

| Trial | Public readiness from launch | FastAPI ready | Tomcat initialized | Flyway connected | Eight migrations validated | Peak at readiness | CPU usage and throttled periods |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | 252.3 s | 130.9 s | 157.0 s | 184.0 s | 190.6 s | 241.0 MB | 24.42 CPU s, 2,412 / 2,534 periods |
| 2 | 253.6 s | 131.0 s | 156.8 s | 182.5 s | 186.6 s | 261.9 MB | 23.71 CPU s, 2,337 / 2,511 periods |
| 3 | 256.7 s | 130.8 s | 156.8 s | 181.8 s | 186.0 s | 249.1 MB | 23.67 CPU s, 2,323 / 2,534 periods |

Internal milestones are relative to supervisor process launch. Public readiness includes Docker launch and the probe interval. No trial recorded an OOM event or applied a new migration. All exceeded four minutes. A connection-only probe at 0.1 CPU first failed with SQLSTATE `08001` after 20.80 seconds. The comparison then connected in 4.83 seconds on the host and 16.30 seconds in the capped container. These measurements cover TLS and authentication together. They do not identify Neon's compute state or explain why the peer closed the earlier handshake.

Render documents a 15-minute window for a new deploy to become healthy. Individual HTTP health probes must receive a successful response within five seconds. Free web services spin down after 15 minutes without inbound traffic and wake on a subsequent request. The documented wake-up time is approximate. Validate it on the actual host. [Render health checks](https://render.com/docs/health-checks) · [Render Free idle behavior](https://render.com/docs/free)

The synthetic workflow under the same cap passed authentication, secure cookies, CSRF, tenant isolation, document indexing, cited simulated drafting, internal service authorization, approval, reporting and audit access. Across 59 completed HTTP requests, median latency was 1.14 seconds and the maximum was 18.09 seconds. Peak memory during startup and workload was 259.5 MB, with zero OOM events. The workload uses the packaged HTTP interface. Hosted browser behavior remains a release check.

An interrupted job rehearsal at the unchanged cap reached readiness again in 232.9 seconds and rejected the prior session. Reauthentication timed out at the test client's 20-second limit. The scoped Neon read confirmed the earlier approval remained approved, while the interrupted test run remained `RUNNING` when the test stopped. Full recovery at the Free cap did not pass. Temporary synthetic sign-ins were disabled and their records retained.

The follow-up inspection confirmed the restart worker reclaimed the same job. The job's persisted counter had advanced to attempt two, its second 65-second lease had expired, and the row was still eligible for claim. No successful steps or approval had been committed for that run at that point. A standalone BCrypt cost-12 verification took 5.71–6.39 seconds at 0.1 CPU without database or HTTP work. The recovery harness now allows up to 55 seconds per HTTP response while leaving authentication and the proxy timeout intact.

One follow-up startup reached Flyway validation after the previous 300-second supervisor deadline and then exited before readiness. The supervisor now allows up to ten minutes to initialize, within Render's documented window for a new deployment. The health endpoint remains unavailable until both internal services pass readiness checks.

With the longer startup allowance, the first targeted run became ready in 283.6 seconds. Fresh sign-in and its authenticated workspace read completed in 28.49 seconds. The previously interrupted workflow exhausted its third attempt with `PROGRESS_UNAVAILABLE`, leaving one failed run and zero approvals. The prior approved enquiry remained approved. That historical error code grouped callback transport errors and HTTP rejections. The AI service now logs only the callback exception class or status code. The Render image allows eight seconds per callback, while the default local profile retains the existing three seconds.

The revised image passed a fresh interrupted Billing run at 0.1 CPU, 512 MB and no swap. Cold readiness took 374.6 seconds, restart readiness took 133.1 seconds, and fresh sign-in plus workspace read took 17.80 seconds after the old session was rejected. While stopped, Neon showed the original lease expire with zero committed steps or approvals. After restart the same run succeeded on attempt two. PostgreSQL recorded six successful steps, one workflow run, one pending review and one terminal audit event. Harbor could not read the Northwind run, and a previously approved enquiry stayed approved.

## Free alternatives

Separate Render Free web services cannot receive private traffic through the platform's private network. Giving Spring and FastAPI their own public service URLs would require a different ingress and access-control design, and the Spring process would still have the same CPU quota. Keep the single-origin boundary intact.

An eligible OCI Always Free Ampere A1 VM can run the existing private service topology with one public HTTPS proxy and the same Neon database. The four build and runtime base images publish Linux ARM64 variants. Full ARM64 package builds, home-region capacity, Always Free eligibility, and idle reclamation behavior must still be verified before provisioning. Cloud Run also supports a Free usage allowance, but usage outside it is billed and keeping background workers active changes the cost model.

[OCI Always Free resources](https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm) · [Cloud Run pricing](https://cloud.google.com/run/pricing) · [Spring Boot JVM AOT cache](https://docs.spring.io/spring-boot/reference/packaging/aot-cache.html)

[Render Free constraints](https://render.com/docs/free) · [Health checks](https://render.com/docs/health-checks) · [Secret configuration](https://render.com/docs/configure-environment-variables)
