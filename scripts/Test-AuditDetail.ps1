$ErrorActionPreference = 'Stop'
$api = 'http://localhost:5173/api/v1'
$demo = (Get-Content -LiteralPath .env | Where-Object { $_ -match '^DEMO_PASSWORD=' } | Select-Object -First 1) -replace '^DEMO_PASSWORD=', ''

function Open-Session($email) {
    $session = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
    $csrf = Invoke-RestMethod "$api/auth/csrf" -WebSession $session -TimeoutSec 15
    Invoke-WebRequest "$api/auth/login" -WebSession $session -Method Post -TimeoutSec 15 -Body @{
        email = $email
        password = $demo
    } -Headers @{ $csrf.headerName = $csrf.token } | Out-Null
    return $session
}
function Call($session, $path, [int]$expected = 200, $body = $null, $method = 'GET') {
    $options = @{Uri="$api$path"; Method=$method; TimeoutSec=15; SkipHttpErrorCheck=$true}
    if ($session) { $options.WebSession=$session }
    if ($method -ne 'GET') {
        $csrf = Invoke-RestMethod "$api/auth/csrf" -WebSession $session -TimeoutSec 10
        $options.Headers = @{ $csrf.headerName=$csrf.token; 'Idempotency-Key'=[guid]::NewGuid().ToString() }
        if ($null -ne $body) { $options.ContentType='application/json'; $options.Body=$body | ConvertTo-Json -Compress }
    }
    $response = Invoke-WebRequest @options
    if ($response.StatusCode -ne $expected) { throw "Expected HTTP $expected; received $($response.StatusCode) for $path." }
    if ($response.Content -and $expected -lt 400) { return $response.Content | ConvertFrom-Json }
}
function Sql($statement) {
    $rows = $statement | docker compose exec -T db psql -U postgres -d autoflow -v ON_ERROR_STOP=1 -qAt
    if ($LASTEXITCODE -ne 0) { throw 'Could not locate the audit fixture.' }
    return $rows
}

$operator = Open-Session 'operator@example.test'
$northReviewer = Open-Session 'northwind-reviewer@example.test'
$harborReviewer = Open-Session 'reviewer@example.test'
$northMember = (Call $operator '/me').memberships | Where-Object role -eq 'AUDITOR' | Select-Object -First 1
$harborMember = (Call $harborReviewer '/me').memberships[0]
$north = [guid]::Parse($northMember.organizationId)
$harbor = [guid]::Parse($harborMember.organizationId)
$harborEvent = [guid]::Parse((Sql "SELECT id FROM audit_events WHERE org_id='$harbor' ORDER BY occurred_at DESC LIMIT 1;"))
$n = "/orgs/$north"
$h = "/orgs/$harbor"

Call $operator "$n/selection" 204 $null 'POST'
$latest = @(Call $operator "$n/audit-events?action=WORKSPACE_SELECTED&limit=1")[0]
$event = Call $operator "$n/audit-events/$($latest.id)"
if ($event.id -ne $latest.id -or $event.action -ne $latest.event -or !$event.timestamp -or
    $event.resourceType -ne 'WORKSPACE' -or $event.resourceId -ne $north -or $event.actor.kind -ne 'HUMAN' -or
    $event.actor.email -ne 'operator@example.test' -or $event.actor.role -or $event.correlationId) {
    throw 'Unexpected human workspace event detail.'
}
Write-Output 'PASS human actor snapshot and workspace resource.'

Call $null "$n/audit-events/$($event.id)" 401
Call $northReviewer "$n/audit-events/$($event.id)" 403
Call $operator "$h/audit-events/$harborEvent" 404
Call $operator "$n/audit-events/$harborEvent" 404
Call $operator "$n/audit-events/$([guid]::NewGuid())" 404
Write-Output 'PASS authentication, auditor role, tenant path and foreign event ID denial.'

$legacyRow = Sql "SELECT id || '|' || actor_id FROM audit_events WHERE org_id='$north' AND actor_kind IS NULL ORDER BY occurred_at DESC LIMIT 1;"
$temporaryLegacyId = $null
if (!$legacyRow) {
    $temporaryLegacyId = [guid]::NewGuid()
    $legacyMember = [guid]::Parse($northMember.userId)
    Sql "INSERT INTO audit_events (org_id, id, actor_id, event_name) VALUES ('$north', '$temporaryLegacyId', '$legacyMember', 'WORKSPACE_SELECTED');" | Out-Null
    $legacyRow = "$temporaryLegacyId|$legacyMember"
}
try {
    $legacyId, $legacyMember = $legacyRow -split '\|'
    $legacy = Call $operator "$n/audit-events/$legacyId"
    if ($legacy.actor.kind -ne 'UNKNOWN' -or $legacy.actor.recordedMemberId -ne $legacyMember -or
        $legacy.actor.memberId -or $legacy.actor.email -or $legacy.actor.role -or $legacy.correlationId) {
        throw 'Legacy attribution was incorrectly inferred.'
    }
} finally {
    if ($temporaryLegacyId) {
        Sql "DELETE FROM audit_events WHERE org_id='$north' AND id='$temporaryLegacyId';" | Out-Null
    }
}
Write-Output 'PASS legacy attribution remains unknown with the recorded member ID.'

$marker = [guid]::NewGuid().ToString('N')
$record = Call $operator "$n/enquiries" 201 @{
    customerName="Customer $marker"; customerEmail="$marker@example.test"; source='WEB'; category='GENERAL'; priority='NORMAL'
    subject="Reporting outage $marker"; message="The reporting portal is unavailable. Private fixture $marker."
} 'POST'
$queued = Call $operator "$n/enquiries/$($record.enquiry.id)/runs" 202 $null 'POST'
$run = [guid]::Parse($queued.run.id)
for ($i = 0; $i -lt 35; $i++) {
    $result = Call $operator "$n/runs/$run"
    if ($result.run.state -in 'SUCCEEDED','FAILED') { break }
    Start-Sleep -Seconds 1
}
if ($result.run.state -ne 'SUCCEEDED') { throw 'Audit workflow fixture did not succeed.' }
$workerId = Sql "SELECT id FROM audit_events WHERE org_id='$north' AND workflow_run_id='$run' AND event_name='WORKFLOW_AWAITING_APPROVAL';"
$worker = Call $operator "$n/audit-events/$workerId"
if ($worker.actor.kind -ne 'WORKER' -or $worker.actor.initiatedByMemberId -ne $northMember.userId -or
    $worker.actor.memberId -or $worker.actor.email -or $worker.resourceType -ne 'WORKFLOW_RUN' -or
    $worker.resourceId -ne $run -or $worker.correlationId -ne $run -or $worker.metadata.nextStatus -ne 'AWAITING_APPROVAL') {
    throw 'Incorrect worker attribution or workflow audit context.'
}
Write-Output 'PASS worker attribution, run correlation and status metadata.'

$pending = Call $northReviewer "$n/approvals/$run"
Call $northReviewer "$n/approvals/$run/decisions" 200 @{
    version=$pending.version; revision=$pending.revision; decision='APPROVE'; comment="Private comment $marker"
} 'POST' | Out-Null
$approvalId = Sql "SELECT id FROM audit_events WHERE org_id='$north' AND workflow_run_id='$run' AND event_name='APPROVAL_APPROVED';"
$review = Call $operator "$n/audit-events/$approvalId"
if ($review.actor.kind -ne 'HUMAN' -or $review.actor.role -ne 'APPROVER' -or
    $review.actor.email -ne 'northwind-reviewer@example.test' -or $review.resourceType -ne 'APPROVAL' -or
    $review.resourceId -ne $run -or $review.correlationId -ne $worker.correlationId -or
    $review.metadata.approvalRevision -ne $pending.revision -or $review.metadata.nextStatus -ne 'APPROVED') {
    throw 'Unexpected approved event attribution, revision or correlation.'
}
foreach ($detail in $worker, $review) {
    $json = $detail | ConvertTo-Json -Depth 10 -Compress
    if ($json -match $marker -or $json -match '"(?:password|token|secret|comment|message|customerEmail|customerName|body)"\s*:') {
        throw 'Audit detail exposed a sensitive field or marker.'
    }
}
Write-Output 'PASS human reviewer, revision, correlation and redaction of customer data and comments.'
foreach ($target in $run, $record.enquiry.id) {
    $matches = @(Call $operator "$n/audit-events?search=$target")
    if ($worker.id -notin $matches.id -or $review.id -notin $matches.id) {
        throw 'Workflow or enquiry reference search omitted related events.'
    }
}
Write-Output 'PASS resource and correlation search returns related workflow and approval events.'
Write-Output 'Audit detail integration: 6 passed, 0 failed.'
