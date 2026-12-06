param([string]$BaseUrl = 'http://localhost:8080', [switch]$SingleConnection, [switch]$Browser)

$ErrorActionPreference = 'Stop'
$api = "$BaseUrl/api/v1"
$demo = (Get-Content -LiteralPath .env | Where-Object { $_ -match '^DEMO_PASSWORD=' } | Select-Object -First 1) -replace '^DEMO_PASSWORD=', ''
$alpha = 'f1000000-0000-4000-8000-000000000010'
$beta = 'f1000000-0000-4000-8000-000000000020'
$range = '?startDate=2001-03-04&endDate=2001-03-04'

function Sql($statement) {
    $rows = $statement | docker compose exec -T db psql -X -v ON_ERROR_STOP=1 -qAt -U postgres -d autoflow
    if ($LASTEXITCODE -ne 0) { throw 'Analytics fixture SQL failed.' }
    $rows
}
function Login($email) {
    $session = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
    $csrf = Invoke-RestMethod "$api/auth/csrf" -WebSession $session -TimeoutSec 15
    Invoke-WebRequest "$api/auth/login" -Method Post -WebSession $session -TimeoutSec 15 -Body @{
        email=$email; password=$demo
    } -Headers @{ $csrf.headerName=$csrf.token } | Out-Null
    $session
}
function Report($org, $session, $path = 'dashboard', $query = $range, [int]$expected = 200) {
    $options = @{ Uri="$api/orgs/$org/analytics/$path$query"; TimeoutSec=20; SkipHttpErrorCheck=$true }
    if ($session) { $options.WebSession=$session }
    $response = Invoke-WebRequest @options
    if ($response.StatusCode -ne $expected) { throw "Expected $expected for $path$query. Received $($response.StatusCode)." }
    if ($expected -eq 200) { $response.Content | ConvertFrom-Json }
}
function Require($condition, $message) {
    if (!$condition) { throw $message }
    Write-Output "PASS $message"
}

$seed, $assertions = (Get-Content -Raw -LiteralPath scripts/fixtures/analytics-step1.sql) -split 'SET LOCAL ROLE autoflow_app;', 2
if (!$assertions) { throw 'The Step 1 fixture seed boundary is missing.' }
$inserted = $false
try {
    Sql @"
$seed
INSERT INTO memberships(org_id,user_id)
SELECT '$alpha'::uuid,id FROM users WHERE email='operator@example.test' UNION ALL
SELECT '$beta'::uuid,id FROM users WHERE email='reviewer@example.test';
INSERT INTO membership_roles(org_id,user_id,role)
SELECT org_id,user_id,CASE WHEN org_id='$alpha' THEN 'AUDITOR' ELSE 'OPERATOR' END
FROM memberships WHERE org_id IN ('$alpha','$beta') AND user_id <> pg_temp.fixture_id(1);
COMMIT;
"@ | Out-Null
    $inserted = $true
    $auditor = Login 'operator@example.test'
    $operator = Login 'reviewer@example.test'
    $harbor = (Invoke-RestMethod "$api/me" -WebSession $operator).memberships |
        Where-Object role -eq 'APPROVER' | Select-Object -First 1 -ExpandProperty organizationId

    $report = Report $alpha $auditor
    $enquiries = Report $alpha $auditor 'enquiries'
    Require ($report.enquiries.total -eq 3 -and $report.enquiries.syntheticCount -eq 3 -and
        $report.enquiries.byStatus.RESOLVED -eq 2 -and $report.enquiries.byCategory.BILLING -eq 2 -and
        $report.enquiries.dailyIntake[0].count -eq 3 -and $report.range.timezone -eq 'UTC' -and
        ($report.enquiries | ConvertTo-Json -Depth 8 -Compress) -eq ($enquiries.enquiries | ConvertTo-Json -Depth 8 -Compress)) 'Enquiry cohort, UTC boundaries and endpoint parity'
    Require ($report.enquiries.firstResolution.sampleCount -eq 1 -and
        $report.enquiries.firstResolution.averageMs -eq 3600000) 'First resolution excludes repeat resolutions and seeded status'

    $workflow = $report.workflow
    Require ($workflow.created -eq 4 -and $workflow.createdByState.SUCCEEDED -eq 2 -and
        $workflow.succeeded -eq 1 -and $workflow.failed -eq 1 -and $workflow.successRate.fraction -eq 0.5 -and
        $workflow.successRate.sampleCount -eq 2 -and $workflow.processing.averageMs -eq 240000 -and
        $workflow.processing.sampleCount -eq 1 -and $workflow.initialQueueWait.averageMs -eq 60000) 'Workflow denominators, initial queue wait and missing timestamps'
    $agent = $report.agents | Where-Object agent -eq 'classification'
    $response = $report.agents | Where-Object agent -eq 'response'
    Require ($report.agents.Count -eq 6 -and $agent.running -eq 1 -and $agent.failed -eq 1 -and
        $agent.succeeded -eq 1 -and $agent.successRate.fraction -eq 0.5 -and $agent.successRate.sampleCount -eq 2 -and
        $agent.successfulDuration.averageMs -eq 42 -and $response.skipped -eq 1 -and
        $null -eq $response.successRate.fraction) 'Agent retries, status counts and technical success denominator'
    Require ($report.approvals.createdByState.PENDING -eq 1 -and $report.approvals.decisions -eq 2 -and
        $report.approvals.decisionsByAction.REVISION_REQUESTED -eq 2 -and $report.approvals.reviewDuration.sampleCount -eq 2 -and
        $report.approvals.reviewDuration.averageMs -eq 900000) 'Approval decisions and duration use exact revisions'

    $other = Report $beta $operator
    Require ($other.enquiries.total -eq 1 -and $other.enquiries.byCategory.ACCOUNT -eq 1 -and
        $other.workflow.successRate.fraction -eq 0 -and $other.workflow.successRate.sampleCount -eq 1 -and
        $other.approvals.decisions -eq 0 -and
        ($report | ConvertTo-Json -Depth 10 -Compress) -notmatch 'fixture@example.test|customerEmail|errorCode|comment|output') 'Own-workspace auditor and operator access, isolated metrics and aggregate-only DTOs'
    foreach ($path in 'dashboard','enquiries') {
        Report $alpha $null $path $range 401 | Out-Null
        Report $beta $auditor $path $range 404 | Out-Null
        Report $alpha $operator $path $range 404 | Out-Null
        Report $harbor $operator $path $range 403 | Out-Null
        foreach ($invalid in '?startDate=2001-02-29','?startDate=2001-03-05&endDate=2001-03-04',
            '?startDate=2001-01-01&endDate=2002-01-02','?startDate=0000-01-01','?startDate=2001-03-04%2B05:30') {
            Report $alpha $auditor $path $invalid 400 | Out-Null
        }
    }
    Write-Output 'PASS both endpoints enforce 401/403/404 and reject malformed, reversed or oversized ranges'

    $empty = Report $alpha $auditor 'dashboard' '?startDate=2000-01-01&endDate=2000-12-31'
    $default = Report $alpha $auditor 'enquiries' ''
    $utcToday = [datetime]::UtcNow.ToString('yyyy-MM-dd')
    Require ($empty.enquiries.total -eq 0 -and $empty.enquiries.dailyIntake.Count -eq 366 -and
        $empty.enquiries.dailyIntake[-1].count -eq 0 -and
        $empty.enquiries.firstResolution.sampleCount -eq 0 -and $null -eq $empty.enquiries.firstResolution.averageMs -and
        $empty.workflow.successRate.sampleCount -eq 0 -and $null -eq $empty.workflow.successRate.fraction -and
        $null -eq $empty.approvals.reviewDuration.averageMs -and $default.enquiries.dailyIntake.Count -eq 30 -and
        ([datetime]$default.range.endDate).ToString('yyyy-MM-dd') -eq $utcToday) 'Empty metrics, inclusive 366-day limit and default 30 UTC days'

    if ($SingleConnection) {
        $backendIds = "SELECT pid FROM pg_stat_activity WHERE application_name='autoflow-analytics-pool-check';"
        $original = @(Sql $backendIds)
        if ($original.Count -ne 1) { throw 'Expected exactly one physical connection in the dedicated pool.' }
        for ($index=0; $index -lt 6; $index++) {
            if ((Report $alpha $auditor).enquiries.total -ne 3 -or
                (Report $beta $operator).enquiries.total -ne 1) { throw 'Reused connection returned foreign metrics.' }
            Report $alpha $auditor 'dashboard' '?startDate=2001-03-05&endDate=2001-03-04' 400 | Out-Null
            Report $beta $auditor 'dashboard' $range 404 | Out-Null
        }
        Require ((@(Sql $backendIds) -join ',') -eq $original[0]) 'One physical Hikari connection served alternating tenants after successful, invalid and forbidden requests'
        $scope = @(Sql @"
SET ROLE autoflow_app;
BEGIN READ ONLY;
SELECT set_config('autoflow.org_id','$alpha',true) IS NOT NULL;
SELECT count(*)>0 AND bool_and(org_id='$alpha') FROM enquiries;
COMMIT;
SELECT nullif(current_setting('autoflow.org_id',true),'') IS NULL AND NOT EXISTS(SELECT FROM enquiries);
BEGIN READ ONLY;
SELECT set_config('autoflow.org_id','$beta',true) IS NOT NULL;
SELECT count(*)>0 AND bool_and(org_id='$beta') FROM enquiries;
ROLLBACK;
SELECT nullif(current_setting('autoflow.org_id',true),'') IS NULL AND NOT EXISTS(SELECT FROM enquiries);
"@)
        Require (($scope -join ',') -eq 't,t,t,t,t,t') 'Transaction-local tenant scope clears and RLS fails closed after commit and rollback on one PostgreSQL session'
    }
    $spec = Invoke-RestMethod "$BaseUrl/v3/api-docs" -TimeoutSec 15
    foreach ($path in 'dashboard','enquiries') {
        $get = $spec.paths."/api/v1/orgs/{orgId}/analytics/$path".get
        if (!$get -or 'startDate' -notin $get.parameters.name -or 'endDate' -notin $get.parameters.name -or
            !($get.responses.'200'.content.PSObject.Properties.Value.schema)) { throw 'Incomplete OpenAPI analytics contract.' }
        foreach ($status in '400','401','403','404') {
            if ($status -notin $get.responses.PSObject.Properties.Name) { throw "Missing OpenAPI status $status." }
        }
    }
    Write-Output 'PASS live Swagger routes document filters, schemas and HTTP errors'
    if ($Browser) {
        Sql @"
BEGIN;
INSERT INTO memberships(org_id,user_id)
SELECT o.id,u.id FROM organizations o CROSS JOIN users u
WHERE o.id IN ('$alpha','$beta') AND u.email='northwind-reviewer@example.test';
INSERT INTO membership_roles(org_id,user_id,role)
SELECT org_id,user_id,'AUDITOR' FROM memberships
WHERE org_id IN ('$alpha','$beta') AND user_id=(SELECT id FROM users WHERE email='northwind-reviewer@example.test');
COMMIT;
"@ | Out-Null
        node scripts/Test-AnalyticsBrowser.mjs
        if ($LASTEXITCODE -ne 0) { throw 'Analytics browser verification failed.' }
    }
} finally {
    if ($inserted) {
        Sql @"
BEGIN;
DELETE FROM audit_events WHERE org_id IN ('$alpha','$beta');
DELETE FROM approval_events WHERE org_id IN ('$alpha','$beta');
DELETE FROM approval_drafts WHERE org_id IN ('$alpha','$beta');
DELETE FROM approval_requests WHERE org_id IN ('$alpha','$beta');
DELETE FROM workflow_steps WHERE org_id IN ('$alpha','$beta');
DELETE FROM workflow_runs WHERE org_id IN ('$alpha','$beta');
DELETE FROM enquiries WHERE org_id IN ('$alpha','$beta');
DELETE FROM membership_roles WHERE org_id IN ('$alpha','$beta');
DELETE FROM memberships WHERE org_id IN ('$alpha','$beta');
DELETE FROM users WHERE id='f1000000-0000-4000-8000-000000000001' AND email='analytics-step1@example.test';
DELETE FROM organizations WHERE id IN ('$alpha','$beta') AND slug IN ('analytics-step1-alpha','analytics-step1-beta');
COMMIT;
"@ | Out-Null
        Require ((Sql "SELECT count(*) FROM organizations WHERE id IN ('$alpha','$beta');") -eq '0') 'Only temporary analytics fixture workspaces were removed'
    }
}
$passed = if ($SingleConnection) { 12 } else { 10 }
Write-Output "Analytics API integration: $passed passed, 0 failed."
