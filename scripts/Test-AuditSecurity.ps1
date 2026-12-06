$ErrorActionPreference = 'Stop'
$api = 'http://localhost:5173/api/v1'
$demo = (Get-Content -LiteralPath .env | Where-Object { $_ -match '^DEMO_PASSWORD=' } | Select-Object -First 1) -replace '^DEMO_PASSWORD=', ''
if (!$demo) { throw 'Set DEMO_PASSWORD in the local .env before running this test.' }

function Open-Session($email) {
    $session = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
    $csrf = Invoke-RestMethod "$api/auth/csrf" -WebSession $session -TimeoutSec 15
    $response = Invoke-WebRequest "$api/auth/login" -WebSession $session -Method Post -TimeoutSec 15 -SkipHttpErrorCheck -Body @{
        email = $email
        password = $demo
    } -Headers @{ $csrf.headerName = $csrf.token }
    if ($response.StatusCode -ne 204) { throw "Demo login returned HTTP $($response.StatusCode); expected 204." }
    return $session
}

function Invoke-Audit($workspace, $session, [int]$expected) {
    $options = @{ Uri = "$api/orgs/$workspace/audit-events"; SkipHttpErrorCheck = $true; TimeoutSec = 15 }
    if ($session) { $options.WebSession = $session }
    $response = Invoke-WebRequest @options
    if ($response.StatusCode -ne $expected) {
        throw "Audit endpoint returned HTTP $($response.StatusCode); expected $expected."
    }
    return $response
}

function Invoke-ReadOnlySql($sql) {
    $result = $sql | docker compose exec -T db psql -U postgres -d autoflow -v ON_ERROR_STOP=1 -qAt
    if ($LASTEXITCODE -ne 0) { throw 'PostgreSQL audit isolation check could not run.' }
    return $result
}

$auditor = Open-Session 'operator@example.test'
$reviewer = Open-Session 'reviewer@example.test'
$northMember = (Invoke-RestMethod "$api/me" -WebSession $auditor -TimeoutSec 15).memberships |
    Where-Object { $_.slug -eq 'northwind' -and $_.role -eq 'AUDITOR' } | Select-Object -First 1
$harborMembers = @((Invoke-RestMethod "$api/me" -WebSession $reviewer -TimeoutSec 15).memberships |
    Where-Object slug -eq 'harbor')
if (!$northMember -or !$harborMembers.Count -or 'AUDITOR' -in $harborMembers.role) {
    throw 'Expected the Northwind auditor and a Harbor member without the AUDITOR role.'
}
$north = [guid]::Parse($northMember.organizationId)
$harbor = [guid]::Parse($harborMembers[0].organizationId)
if ($north -eq $harbor) { throw 'Expected two distinct demo workspaces.' }

$results = [System.Collections.Generic.List[bool]]::new()
function Assert-Scenario($name, [scriptblock]$check) {
    try {
        & $check
        $results.Add($true)
        Write-Output "PASS $name"
    } catch {
        $results.Add($false)
        Write-Output "FAIL $name — $($_.Exception.Message)"
    }
}

Assert-Scenario 'Unauthenticated audit access returns 401' {
    Invoke-Audit $north $null 401 | Out-Null
}
Assert-Scenario 'Harbor member without AUDITOR receives 403 in Harbor' {
    Invoke-Audit $harbor $reviewer 403 | Out-Null
}
Assert-Scenario 'Northwind auditor receives 200 in Northwind' {
    Invoke-Audit $north $auditor 200 | Out-Null
}
Assert-Scenario 'Northwind auditor receives 404 in Harbor' {
    Invoke-Audit $harbor $auditor 404 | Out-Null
}
Assert-Scenario 'Runtime RLS denies missing context, isolates both tenants and resets after each transaction' {
    $sql = @"
SET ROLE autoflow_app;
BEGIN READ ONLY;
SELECT count(*)=0 FROM audit_events;
COMMIT;
BEGIN READ ONLY;
SELECT set_config('autoflow.org_id', '$north', true) IS NOT NULL;
SELECT count(*)>0 AND bool_and(org_id='$north') FROM audit_events;
COMMIT;
BEGIN READ ONLY;
SELECT count(*)=0 FROM audit_events;
SELECT set_config('autoflow.org_id', '$harbor', true) IS NOT NULL;
SELECT count(*)>0 AND bool_and(org_id='$harbor') FROM audit_events;
COMMIT;
BEGIN READ ONLY;
SELECT count(*)=0 FROM audit_events;
COMMIT;
"@
    $rows = @(Invoke-ReadOnlySql $sql)
    if (($rows -join ',') -ne 't,t,t,t,t,t,t') { throw "Expected seven true RLS assertions; got $($rows -join ',')." }
}
Assert-Scenario 'Every Northwind API event ID belongs to Northwind in PostgreSQL' {
    $response = Invoke-Audit $north $auditor 200
    $events = @($response.Content | ConvertFrom-Json)
    if (!$events.Count) { throw 'Expected a nonempty Northwind audit response.' }
    $ids = ($events | ForEach-Object { "'$([guid]::Parse($_.id))'::uuid" }) -join ','
    $sql = @"
SET ROLE autoflow_app;
BEGIN READ ONLY;
SELECT set_config('autoflow.org_id', '$north', true) IS NOT NULL;
SELECT count(*) FROM audit_events WHERE org_id='$north' AND id IN ($ids);
COMMIT;
BEGIN READ ONLY;
SELECT set_config('autoflow.org_id', '$harbor', true) IS NOT NULL;
SELECT count(*) FROM audit_events WHERE org_id='$harbor' AND id IN ($ids);
COMMIT;
"@
    $rows = @(Invoke-ReadOnlySql $sql)
    if (($rows -join ',') -ne "t,$($events.Count),t,0") {
        throw 'Northwind response includes an unknown, duplicate or Harbor event ID.'
    }
    Write-Output "Verified $($events.Count) returned event IDs."
}

$passed = @($results | Where-Object { $_ }).Count
$failed = $results.Count - $passed
Write-Output "Audit security: $passed passed, $failed failed."
if ($failed) { exit 1 }
