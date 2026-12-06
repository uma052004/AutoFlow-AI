$ErrorActionPreference = 'Stop'
$api = 'http://localhost:5173/api/v1'
$demo = (Get-Content -LiteralPath .env | Where-Object { $_ -match '^DEMO_PASSWORD=' } | Select-Object -First 1) -replace '^DEMO_PASSWORD=', ''

function Session($email) {
    $session = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
    $csrf = Invoke-RestMethod "$api/auth/csrf" -WebSession $session -TimeoutSec 15
    Invoke-WebRequest "$api/auth/login" -WebSession $session -Method Post -TimeoutSec 15 -Body @{
        email = $email; password = $demo
    } -Headers @{ $csrf.headerName = $csrf.token } | Out-Null
    return $session
}
function Sql($sql) {
    $rows = $sql | docker compose exec -T db psql -U postgres -d autoflow -v ON_ERROR_STOP=1 -qAt
    if ($LASTEXITCODE -ne 0) { throw 'Audit export fixture operation failed.' }
    return $rows
}
function Export($org, $session, $query = '', [int]$expected = 200) {
    $options = @{ Uri="$api/orgs/$org/audit-events/export$query"; TimeoutSec=30; SkipHttpErrorCheck=$true }
    if ($session) { $options.WebSession = $session }
    $response = Invoke-WebRequest @options
    if ($response.StatusCode -ne $expected) { throw "Expected HTTP $expected. Received $($response.StatusCode)." }
    return $response
}

$auditor = Session 'operator@example.test'
$northReviewer = Session 'northwind-reviewer@example.test'
$harborReviewer = Session 'reviewer@example.test'
$northMember = (Invoke-RestMethod "$api/me" -WebSession $auditor).memberships | Where-Object role -eq 'AUDITOR' | Select-Object -First 1
$harborMember = (Invoke-RestMethod "$api/me" -WebSession $harborReviewer).memberships[0]
$north = [guid]::Parse($northMember.organizationId)
$harbor = [guid]::Parse($harborMember.organizationId)
$actor = [guid]::Parse($northMember.userId)
$foreignActor = [guid]::Parse($harborMember.userId)
$action = 'AUDIT_EXPORT_TEST_' + [guid]::NewGuid().ToString('N').ToUpperInvariant()
$foreign = [guid]::NewGuid()
$formula = [guid]::NewGuid()
$tag = "?action=$action&startDate=2001-03-04&endDate=2001-03-04"
$columns = 'event_id,action,timestamp_utc,actor_type,actor_email,recorded_role,resource_type,resource_id,correlation_id'

try {
    Sql @"
BEGIN;
INSERT INTO audit_events(org_id,actor_id,event_name,occurred_at,next_status)
SELECT '$north','$actor','$action','2001-03-04 12:00:00.123456+00','APPROVED' FROM generate_series(1,520);
INSERT INTO audit_events(org_id,actor_id,event_name,occurred_at,next_status) VALUES
('$north','$actor','$action','2001-03-03 23:59:59.999999+00','APPROVED'),
('$north','$actor','$action','2001-03-04 23:59:59.999999+00','RESOLVED'),
('$north','$actor','$action','2001-03-05 00:00:00+00','APPROVED');
INSERT INTO audit_events(org_id,id,actor_id,event_name,occurred_at,next_status)
VALUES ('$harbor','$foreign','$foreignActor','$action','2001-03-04 12:00:00+00','APPROVED');
INSERT INTO audit_events(org_id,id,actor_id,event_name,occurred_at,actor_kind,actor_email,actor_role,previous_status)
VALUES ('$north','$formula','$actor','  =1+1, "safe"','2001-03-04 13:00:00+05:30',
        'HUMAN','+reader@example.test','AUDITOR','PRIVATE_EXPORT_MARKER');
COMMIT;
"@ | Out-Null

    $raw = Export $north $auditor
    $all = @($raw.Content | ConvertFrom-Csv)
    $ids = @(Sql "SELECT id FROM audit_events WHERE org_id='$north' ORDER BY occurred_at DESC,id DESC;")
    if (($all.event_id -join ',') -ne ($ids -join ',') -or
        ([string]$raw.Headers['Content-Type']) -notmatch '^text/csv' -or
        ([string]$raw.Headers['Content-Disposition']) -notmatch 'attachment.*audit-events.csv' -or
        ([string]$raw.Headers['Cache-Control']) -notmatch 'no-store' -or
        ($raw.Content -split '\r?\n')[0] -ne $columns) { throw 'Unfiltered export differs from tenant ordering or CSV contract.' }
    Write-Output 'PASS unfiltered export matches all tenant IDs in database order and serves a private CSV attachment.'

    $filtered = @( (Export $north $auditor "$tag&search=approved").Content | ConvertFrom-Csv )
    $expected = @(Sql "SELECT id FROM audit_events WHERE org_id='$north' AND event_name='$action' AND next_status='APPROVED' AND occurred_at >= '2001-03-04 00:00:00+00' AND occurred_at < '2001-03-05 00:00:00+00' ORDER BY occurred_at DESC,id DESC;")
    if ($filtered.Count -ne 520 -or ($filtered.event_id -join ',') -ne ($expected -join ',')) {
        throw 'Combined export filters or batch continuation differ from the database ordering.'
    }
    $single = @((Export $north $auditor "$tag&search=$($expected[0])").Content | ConvertFrom-Csv)
    if ($single.Count -ne 1 -or $single[0].event_id -ne $expected[0]) { throw 'Exact ID export filter failed.' }
    Write-Output 'PASS combined filters, UUID search and all 520 records across three database batches.'

    $legacy = $filtered[0]
    if ($legacy.actor_type -ne 'UNKNOWN' -or $legacy.resource_type -ne 'UNKNOWN' -or
        $legacy.actor_email -or $legacy.recorded_role -or $legacy.resource_id -or $legacy.correlation_id) {
        throw 'Legacy export returned unrecorded values.'
    }
    $escaped = @($all | Where-Object event_id -eq $formula)[0]
    if ($escaped.action -ne "'  =1+1, `"safe`"" -or $escaped.actor_email -ne "'+reader@example.test" -or
        $escaped.recorded_role -ne 'AUDITOR' -or $escaped.timestamp_utc -ne '2001-03-04T07:30:00Z' -or
        $raw.Content -match 'PRIVATE_EXPORT_MARKER') { throw 'CSV escaping, formula defense, UTC or redaction failed.' }
    Write-Output 'PASS legacy blanks, CSV escaping, formula defense, UTC conversion and metadata redaction.'

    $empty = Export $north $auditor "?search=$foreign" 204
    if ($empty.Content -or $empty.Headers['Content-Disposition']) { throw 'Empty response included a file.' }
    Export $north $auditor '?search=invalid' 400 | Out-Null
    Export $north $auditor '?startDate=2001-03-05&endDate=2001-03-04' 400 | Out-Null
    Write-Output 'PASS empty export and invalid search or date range.'

    Export $north $null '' 401 | Out-Null
    Export $north $northReviewer '' 403 | Out-Null
    Export $harbor $auditor '' 404 | Out-Null
    Export $harbor $harborReviewer '' 403 | Out-Null
    if ($foreign.ToString() -in $all.event_id) { throw 'Export included a cross-tenant event.' }
    $remaining = @(Sql "SELECT id FROM audit_events WHERE org_id='$north' ORDER BY occurred_at DESC,id DESC;")
    if (($remaining -join ',') -ne ($ids -join ',')) { throw 'Export changed the source audit records.' }
    Write-Output 'PASS HTTP 401/403/404, tenant record exclusion and audit record integrity.'
} finally {
    Sql "DELETE FROM audit_events WHERE (org_id='$north' AND (event_name='$action' OR id='$formula')) OR (org_id='$harbor' AND id='$foreign');" | Out-Null
}
Write-Output 'Audit export integration: 5 passed, 0 failed.'
