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

function Sql($statement) {
    $rows = $statement | docker compose exec -T db psql -U postgres -d autoflow -v ON_ERROR_STOP=1 -qAt
    if ($LASTEXITCODE -ne 0) { throw 'Audit pagination fixture or lookup failed.' }
    return $rows
}

function Get-Audit($workspace, $session, $suffix, [int]$expected = 200) {
    $options = @{ Uri = "$api/orgs/$workspace/audit-events$suffix"; TimeoutSec = 15; SkipHttpErrorCheck = $true }
    if ($session) { $options.WebSession = $session }
    $response = Invoke-WebRequest @options
    if ($response.StatusCode -ne $expected) {
        throw "Expected HTTP $expected; received $($response.StatusCode) for $suffix."
    }
    return $response
}

$auditor = Open-Session 'operator@example.test'
$reviewer = Open-Session 'reviewer@example.test'
$northMember = (Invoke-RestMethod "$api/me" -WebSession $auditor).memberships | Where-Object role -eq 'AUDITOR' | Select-Object -First 1
$harborMember = (Invoke-RestMethod "$api/me" -WebSession $reviewer).memberships[0]
$north = [guid]::Parse($northMember.organizationId)
$harbor = [guid]::Parse($harborMember.organizationId)
$northActor = [guid]::Parse($northMember.userId)
$harborActor = [guid]::Parse($harborMember.userId)
$action = 'AUDIT_TEST_' + [guid]::NewGuid().ToString('N').ToUpperInvariant()
$tag = "?action=$action&startDate=2001-02-03&endDate=2001-02-03"
$cases = [System.Collections.Generic.List[bool]]::new()

function Check($name, [scriptblock]$test) {
    try {
        & $test
        $cases.Add($true)
        Write-Output "PASS $name"
    } catch {
        $cases.Add($false)
        Write-Output "FAIL $name — $($_.Exception.Message)"
    }
}

try {
    Sql @"
BEGIN;
INSERT INTO audit_events(org_id,actor_id,event_name,occurred_at)
SELECT '$north','$northActor','$action','2001-02-03 12:00:00.123456+00' FROM generate_series(1,105);
INSERT INTO audit_events(org_id,actor_id,event_name,occurred_at) VALUES
('$north','$northActor','$action','2001-02-03 00:00:00+00'),
('$north','$northActor','$action','2001-02-03 23:59:59.999999+00'),
('$north','$northActor','$action','2001-02-02 23:59:59.999999+00'),
('$north','$northActor','$action','2001-02-04 00:00:00+00'),
('$harbor','$harborActor','$action','2001-02-03 12:00:00.123456+00');
COMMIT;
"@ | Out-Null
    $expected = @(Sql "SELECT id FROM audit_events WHERE org_id='$north' AND event_name='$action' AND occurred_at >= '2001-02-03 00:00:00+00' AND occurred_at < '2001-02-04 00:00:00+00' ORDER BY occurred_at DESC,id DESC;")

    $first = Get-Audit $north $auditor "$tag&limit=25"
    $firstCursor = @($first.Headers['X-Next-Cursor'])[0]
    Check 'Traverses 107 events in exact database order, including tied timestamps' {
        $seen = [System.Collections.Generic.List[string]]::new()
        $page = $first
        for ($i = 0; $i -lt 6; $i++) {
            $items = @($page.Content | ConvertFrom-Json)
            if (!$items.Count -or $items.Count -gt 25) { throw 'Unexpected page size.' }
            foreach ($item in $items) {
                if ($item.event -ne $action) { throw 'Action filter leaked another event type.' }
                $seen.Add($item.id)
            }
            $next = @($page.Headers['X-Next-Cursor'])[0]
            if (!$next) { break }
            $page = Get-Audit $north $auditor "$tag&limit=25&cursor=$([uri]::EscapeDataString($next))"
        }
        if ($i -ge 6 -or $seen.Count -ne 107 -or ($seen -join ',') -ne ($expected -join ',')) {
            throw 'The traversal did not finish with exactly the expected event IDs and order.'
        }
    }
    Check 'Action-only filter includes both date boundary neighbours and excludes Harbor' {
        $large = Get-Audit $north $auditor "?action=$action"
        $items = @($large.Content | ConvertFrom-Json)
        $next = @($large.Headers['X-Next-Cursor'])[0]
        if ($items.Count -ne 100 -or !$next) { throw 'Expected 100 events plus a continuation.' }
        $tail = Get-Audit $north $auditor "?action=$action&cursor=$next"
        $remaining = @($tail.Content | ConvertFrom-Json)
        if ($remaining.Count -ne 9 -or $tail.Headers['X-Next-Cursor']) { throw 'Expected the remaining nine Northwind events.' }
    }
    Check 'Date-only and cleared filters work' {
        $datePage = Get-Audit $north $auditor '?startDate=2001-02-03&endDate=2001-02-03&limit=1'
        $dated = @($datePage.Content | ConvertFrom-Json)[0]
        if (([datetimeoffset]$dated.occurredAt).UtcDateTime.ToString('yyyy-MM-dd') -ne '2001-02-03') {
            throw 'Date-only filter returned a different UTC day.'
        }
        $all = Get-Audit $north $auditor '?limit=1'
        if (@($all.Content | ConvertFrom-Json)[0].id -eq $dated.id) { throw 'Clearing filters did not restore the newest events.' }
    }
    Check 'Empty results have no continuation' {
        $none = Get-Audit $north $auditor "?action=$action&startDate=2001-02-05"
        if (@($none.Content | ConvertFrom-Json).Count -ne 0 -or $none.Headers['X-Next-Cursor']) {
            throw 'An empty result included events or a continuation.'
        }
    }
    Check 'Malformed or mismatched cursors, invalid ranges and page sizes return 400' {
        Get-Audit $north $auditor '?cursor=invalid' 400 | Out-Null
        Get-Audit $north $auditor "?cursor=$firstCursor" 400 | Out-Null
        Get-Audit $north $auditor '?startDate=2001-02-04&endDate=2001-02-03' 400 | Out-Null
        Get-Audit $north $auditor '?limit=101' 400 | Out-Null
    }
    Check 'Pagination and action discovery preserve workspace and auditor checks' {
        Get-Audit $north $null "$tag&cursor=$firstCursor" 401 | Out-Null
        Get-Audit $harbor $reviewer "$tag&cursor=$firstCursor" 403 | Out-Null
        Get-Audit $harbor $auditor "$tag&cursor=$firstCursor" 404 | Out-Null
        Get-Audit $harbor $reviewer '/actions' 403 | Out-Null
        Get-Audit $harbor $auditor '/actions' 404 | Out-Null
        $options = Get-Audit $north $auditor '/actions'
        if ($action -notin @($options.Content | ConvertFrom-Json)) { throw 'The tenant action list omitted its fixture.' }
    }
    Check 'Exact UUID search combines with action and dates and binds continuation' {
        $found = Get-Audit $north $auditor "$tag&search=$($expected[0])"
        $items = @($found.Content | ConvertFrom-Json)
        if ($items.Count -ne 1 -or $items[0].id -ne $expected[0]) { throw 'Event UUID did not match exactly.' }
        $firstMatch = Get-Audit $north $auditor "$tag&search=$northActor&limit=1"
        $next = @($firstMatch.Headers['X-Next-Cursor'])[0]
        if (!$next) { throw 'Missing search continuation.' }
        $second = Get-Audit $north $auditor "$tag&search=$($northActor.ToString().ToUpperInvariant())&limit=1&cursor=$next"
        if (@($second.Content | ConvertFrom-Json)[0].id -ne $expected[1]) { throw 'Search changed database ordering.' }
        Get-Audit $north $auditor "$tag&cursor=$next" 400 | Out-Null
        Get-Audit $north $auditor "$tag&search=$($expected[0])&cursor=$next" 400 | Out-Null
    }
    Check 'Search uses allowlisted statuses and excludes internal system identity' {
        Sql "UPDATE audit_events SET next_status='APPROVED', actor_kind='SYSTEM' WHERE org_id='$north' AND event_name='$action' AND id='$($expected[0])';" | Out-Null
        $status = Get-Audit $north $auditor "$tag&search=approved"
        $items = @($status.Content | ConvertFrom-Json)
        if ($items.Count -ne 1 -or $items[0].id -ne $expected[0]) { throw 'Recorded status did not match.' }
        $memberPage = Get-Audit $north $auditor "$tag&search=$northActor&limit=1"
        if (@($memberPage.Content | ConvertFrom-Json)[0].id -ne $expected[1]) { throw 'Internal system association was searchable.' }
        Get-Audit $north $auditor "$tag&search=customer@example.test" 400 | Out-Null
    }
    Check 'Search enforces audit permissions and does not return foreign identifiers' {
        $foreign = Sql "SELECT id FROM audit_events WHERE org_id='$harbor' AND event_name='$action';"
        $hidden = Get-Audit $north $auditor "?search=$foreign"
        if (@($hidden.Content | ConvertFrom-Json).Count) { throw 'Search leaked a foreign event.' }
        Get-Audit $north $null "?search=$($expected[0])" 401 | Out-Null
        Get-Audit $harbor $reviewer "?search=$foreign" 403 | Out-Null
        Get-Audit $harbor $auditor "?search=$foreign" 404 | Out-Null
    }
} finally {
    Sql "DELETE FROM audit_events WHERE org_id IN ('$north','$harbor') AND event_name='$action';" | Out-Null
}
$passed = @($cases | Where-Object { $_ }).Count
$failed = $cases.Count - $passed
Write-Output "Audit pagination: $passed passed, $failed failed."
if ($failed) { exit 1 }
