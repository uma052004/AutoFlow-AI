# Analytics Dashboard implementation plan

Approved scope covers workspace-specific enquiry, workflow, AI agent, approval, and timing analytics. Use real PostgreSQL records and the existing responsive AutoFlow AI workspace. This plan excludes delivery execution, settings, external AI calls, and cross-workspace reporting.

## Architecture and API

- Add a read-only Spring analytics feature backed by parameterized PostgreSQL aggregates. Run the dashboard queries in one read-only consistent snapshot using the existing runtime role and tenant-binding service. Keep FastAPI and the existing Overview API independent.
- Enable the React workspace route `/workspace/{orgId}/analytics`. Reuse the workspace shell, styles, and accessible UI primitives.
- Add `GET /api/v1/orgs/{orgId}/analytics/dashboard` for all KPI groups, daily series, and effective date range.
- Add `GET /api/v1/orgs/{orgId}/analytics/enquiries` using the shared enquiry aggregates for totals, current status, categories, daily intake, and measured resolution time.
- Both endpoints accept inclusive UTC calendar dates `startDate` and `endDate`. Default to the latest 30 UTC days, including today, and accept at most 366 days. Translate dates to half-open timestamp bounds. Return 400 for invalid ranges. Zero counts are valid. Rates and averages with no eligible observations are null and include a sample count of zero.
- Require an active tenant membership with `OPERATOR` or `AUDITOR`. Return 401 for no session, 403 for insufficient role, and 404 for inaccessible workspaces. Bind transaction-local tenant context, retain forced RLS, and include `org_id` in every business query and join. Return aggregate DTOs without PII, drafts, comments, or agent payloads.

## Metric definitions and query rules

| Metric | Source, denominator, and time basis |
|---|---|
| Enquiry intake and status | Use `enquiries.created_at` in range. Count each enquiry once, group by its current status and category, and bucket intake by UTC day. Current status is a snapshot of the intake cohort. |
| Workflow volume and states | Group `workflow_runs` created in range by their current state. Each run is counted once, regardless of retries. |
| Workflow success rate | For runs finished in range, divide succeeded runs by succeeded plus failed runs. Queued and running runs are ineligible. Manual triage can be a technically successful run. |
| Average workflow processing and queue time | Use completed runs finished in range with a valid start and finish. Average finish minus first start, including retry waits. Initial queue wait averages first start minus creation for those runs with valid ordering. Return separate sample counts and durations in milliseconds. |
| Agent counts and technical success | Group `workflow_steps` updated in range by agent and status. Each stored `(org_id,run_id,attempt,agent)` is one attempt. Count succeeded, failed, and skipped separately. Divide succeeded by succeeded plus failed. Running and skipped attempts are ineligible for the rate. |
| Average agent duration | For steps updated in range, average recorded `duration_ms` of succeeded attempts and report its sample count. Failed steps may have been closed by the worker without full timing. |
| Approval request status | Group requests created in range by their current state. This is the current state of that request cohort. |
| Approval decisions and review time | Use immutable decisions `APPROVED`, `REJECTED`, and `REVISION_REQUESTED` occurring in range. Join to the exact draft on `(org_id,approval_id,revision)`. Average decision time minus that draft's creation time for valid intervals and report the sample count. Keep each revision's decision even if the request returns to pending. |
| Average enquiry resolution time | Find the first recorded `ENQUIRY_STATUS_CHANGED` transition into `RESOLVED` across each enquiry's full history before applying the date range to that event. Average its timestamp minus intake time for valid intervals. Count a reopened enquiry once. A record already marked resolved with no qualifying transition contributes to status totals only. |

Aggregate domains independently to avoid multiplying rows across runs, steps, and revisions. Fill missing UTC daily buckets with zeros. Label persisted demo records in local workspaces. Use existing indexes first and measure representative query plans with `EXPLAIN (ANALYZE, BUFFERS)` before proposing additive indexes. No production backfill is required.

## Known data limitations

Agent execution rates measure technical performance. Ground-truth accuracy, token usage, cost, provider-wide failure rates, and exact runtime per workflow retry are unavailable. Existing records support measured first-resolution times, with incomplete legacy coverage, and current status snapshots. Complete historical backlog, email delivery, customer response time, and downstream outcomes are outside current data coverage.

## Frontend requirements

Use `AnalyticsView`, `AnalyticsDateRange`, `KpiCard`, `DailyTrendChart`, `StatusBreakdown`, `AgentPerformanceTable`, and `ApprovalMetrics`. Show metric units, denominators, and coverage. Charts support pointer and keyboard interaction and have equivalent tabular data. Stack cards and constrain table overflow at mobile widths. Distinguish loading, retryable errors, empty ranges, and unavailable measurements. Cancel stale requests and scope state to workspace and effective date range.

## Five-step implementation and acceptance

| Step | Work and acceptance criteria |
|---|---|
| **1. Establish metric definitions and fixtures** | Document denominators, timestamps, and exclusions. Execute controlled PostgreSQL fixtures for two tenants, retries, approval revisions, reopened enquiries, missing timestamps, and UTC boundaries. Demonstrate expected results and rollback. |
| **2. Implement aggregates and API** | Implement the two endpoints and contract tests. Reconcile responses with fixture SQL. Verify dates, empty data, null rates and averages, and correct workflow and agent denominators. Publish the contract in Swagger. |
| **3. Verify tenant security and query performance** | Verify both authorized roles and 401/403/404, foreign workspace denial, fail-closed RLS, and cleared pooled context. Record representative query plans and timings before adding indexes. |
| **4. Build the dashboard** | Enable the workspace route and all components. Date changes refresh all sections, cards and charts agree with the API, and workspace switching clears prior tenant data. Run browser tests for keyboard, desktop/mobile layout, loading, empty, and retry. |
| **5. Run regressions and document the result** | Run Java, frontend, Python, and full-stack suites. Recheck Overview, enquiries, workflows, approvals, knowledge, and Audit Logs including CSV export. Rebuild and check Docker health. Record verified metrics and limitations. |

Steps advance after their acceptance checks pass and the owner authorizes the work. Steps 3–5 were authorized to run sequentially. Step 1 did not alter application routes or schema.

## Running the Step 1 fixture

Run from the workspace root with the local PostgreSQL Compose service healthy.

```powershell
Get-Content -Raw -LiteralPath scripts/fixtures/analytics-step1.sql |
    docker compose exec -T db psql -X -qAt -U postgres -d autoflow
```

The database superuser creates the isolated fixtures inside an uncommitted transaction. Assertions run as `autoflow_app` using the actual forced RLS policies. The script rolls back and verifies that the two fixture organizations are absent. An assertion error stops the script and connection teardown rolls the transaction back.

## Verifying the Step 2 API

Run `pwsh -NoProfile -File scripts/Test-AnalyticsApi.ps1` from the workspace root with the local stack running. This integration check temporarily commits the same fixture records so HTTP sessions can read them, assigns demo memberships only in the fixture workspaces, compares both endpoints with the fixture results, and removes those workspaces and rows in a cleanup transaction.

## Step 3 query baseline

Run `pwsh -NoProfile -File scripts/Measure-AnalyticsQueries.ps1` against the local database. It executes the seven production queries as `autoflow_app` using `EXPLAIN (ANALYZE, BUFFERS)` and rolls back the benchmark workspace. The dataset contains 10,000 enquiries, 5,000 runs, 30,000 agent attempts, 2,500 decisions, and 5,000 resolution transitions.

| Query | 30 days (ms) | 366 days (ms) |
|---|---:|---:|
| Intake | 1.250 | 6.387 |
| First resolution | 8.076 | 11.480 |
| Workflow creation | 0.785 | 2.173 |
| Workflow completion | 1.063 | 6.076 |
| Agent attempts | 4.256 | 12.547 |
| Approval creation | 0.340 | 1.158 |
| Approval decisions | 1.200 | 3.283 |

The short intake window used the existing enquiry inbox index. Wider scans and the resolution and approval hash joins took under 13 ms per query in this run, so the benchmark did not justify an index migration. Times reflect one local run and exclude HTTP and serialization overhead.

The dedicated security check ran `Test-AnalyticsApi.ps1 -SingleConnection` against a temporary backend configured with Hikari minimum and maximum pool size of 1 and the PostgreSQL application name `autoflow-analytics-pool-check`. The script verifies that a single PostgreSQL backend PID serves alternating tenant requests and independently verifies that a PostgreSQL session clears local tenant scope after commit and rollback.

## Verifying the dashboard

With the local Compose stack running, execute `pwsh -NoProfile -File scripts/Test-AnalyticsApi.ps1 -Browser`. The browser check uses installed Chrome and temporary PostgreSQL fixture workspaces, which are removed by the integration runner. Set `ANALYTICS_CHROME_PATH` if Chrome is installed elsewhere.

For manual verification, sign in as an operator or auditor, open Analytics from the workspace navigation, and apply a date range that includes known enquiry activity. Inspect the intake chart with pointer or arrow keys, open its daily data table, and compare totals, sample counts, and outcomes with known records. Switch to another authorized workspace to verify the date controls and metrics are scoped to that workspace.
