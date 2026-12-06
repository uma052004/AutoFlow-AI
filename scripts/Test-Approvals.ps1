$ErrorActionPreference = 'Stop'
$api = 'http://localhost:5173/api/v1'
$demo = (Get-Content -LiteralPath .env | Where-Object { $_ -match '^DEMO_PASSWORD=' } | Select-Object -First 1) -replace '^DEMO_PASSWORD=', ''

function Call($session, $path, [int]$expected = 200, $body = $null, $method = 'GET') {
    $parameters = @{ Uri="$api$path"; Method=$method; TimeoutSec=15; SkipHttpErrorCheck=$true }
    if ($session) { $parameters.WebSession=$session }
    if ($method -ne 'GET') {
        $csrf = Invoke-RestMethod "$api/auth/csrf" -WebSession $session -TimeoutSec 10
        $parameters.Headers = @{ $csrf.headerName = $csrf.token; 'Idempotency-Key' = [guid]::NewGuid().ToString() }
        if ($null -ne $body) { $parameters.ContentType='application/json'; $parameters.Body=$body | ConvertTo-Json -Compress }
    }
    $response = Invoke-WebRequest @parameters
    if ($response.StatusCode -ne $expected) { throw "$method $path returned $($response.StatusCode); expected $expected." }
    if ($response.Content -and $expected -lt 400) { return $response.Content | ConvertFrom-Json }
}

function Login($email) {
    $session = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
    $csrf = Invoke-RestMethod "$api/auth/csrf" -WebSession $session -TimeoutSec 10
    Invoke-WebRequest "$api/auth/login" -WebSession $session -Method Post -TimeoutSec 10 -Body @{email=$email;password=$demo} -Headers @{ $csrf.headerName=$csrf.token } | Out-Null
    return $session
}

$operator = Login 'operator@example.test'
$reviewer = Login 'northwind-reviewer@example.test'
$harbor = Login 'reviewer@example.test'
$north = '/orgs/' + (Call $operator '/me').memberships[0].organizationId
$south = '/orgs/' + (Call $harbor '/me').memberships[0].organizationId

function New-Review($kind) {
    $record = Call $operator "$north/enquiries" 201 @{
        customerName='Approval Test'; customerEmail='approval-test@example.test'; source='WEB'; category='GENERAL'; priority='NORMAL'
        subject="[Approval smoke] $kind - " + [guid]::NewGuid().ToString()
        message='The reporting portal is unavailable. An outage started on 2026-10-18.'
    } 'POST'
    $queued = Call $operator "$north/enquiries/$($record.enquiry.id)/runs" 202 $null 'POST'
    for ($i=0; $i -lt 35; $i++) {
        $run = Call $operator "$north/runs/$($queued.run.id)"
        if ($run.run.state -eq 'FAILED') { throw "Workflow failure $($run.run.errorCode)." }
        if ($run.run.state -eq 'SUCCEEDED') {
            return Call $reviewer "$north/approvals/$($run.run.id)"
        }
        Start-Sleep -Seconds 1
    }
    throw 'Timed out waiting for approval.'
}

$pending = New-Review 'Revision'
$path = "$north/approvals/$($pending.id)"
if ($pending.state -ne 'PENDING' -or !$pending.workflow.retrieval.sources.Count -or
    !$pending.enquiry.message -or $pending.drafts[0].recipient -ne 'approval-test@example.test') { throw 'Incomplete review snapshot.' }
if ($pending.id -notin (Call $reviewer "$north/approvals?state=PENDING").id) { throw 'Pending queue omitted the review.' }
Call $null $path 401
Call $harbor $path 404
Call $harbor "$south/approvals/$($pending.id)" 404
if ($pending.id -in (Call $harbor "$south/approvals").id) { throw 'Cross-tenant approval leaked.' }

$change = @{version=$pending.version;revision=$pending.revision;decision='REQUEST_REVISION';comment='Clarify the next step.'}
Call $operator "$path/decisions" 403 $change 'POST'
Call $harbor "$path/decisions" 404 $change 'POST'
Call $reviewer "$path/draft" 403 @{version=$pending.version;revision=1;subject='Unauthorized';body='Unauthorized'} 'PATCH'
$missing = $change.Clone(); $missing.comment=''
Call $reviewer "$path/decisions" 400 $missing 'POST'
$enquiry = Call $operator "$north/enquiries/$($pending.enquiryId)"
Call $operator "$north/enquiries/$($pending.enquiryId)/status" 409 @{version=$enquiry.version;status='PROCESSING'} 'PATCH'
$cookieOnly = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
foreach ($cookie in $reviewer.Cookies.GetCookies([uri]'http://localhost:5173/')) { $cookieOnly.Cookies.Add($cookie) }
$csrfFailure = Invoke-WebRequest "$api$path/decisions" -WebSession $cookieOnly -Method Post -ContentType 'application/json' -Body ($change | ConvertTo-Json) -SkipHttpErrorCheck
if ($csrfFailure.StatusCode -ne 403) { throw "Decision without CSRF returned $($csrfFailure.StatusCode), expected 403." }

$revision = Call $reviewer "$path/decisions" 200 $change 'POST'
if ($revision.state -ne 'REVISION_REQUESTED' -or $revision.enquiry.status -ne 'PENDING' -or !$revision.decidedAt -or
    $revision.history[0].comment -ne $change.comment) { throw 'Revision request was not recorded.' }
Call $reviewer "$path/decisions" 409 $change 'POST'
if ($pending.id -notin (Call $reviewer "$north/approvals?state=REVISION_REQUESTED").id) { throw 'Revision queue omitted the review.' }

$edit = @{version=$revision.version;revision=$revision.revision;subject='Updated draft';body='Our team can investigate this issue.';comment='Clarified follow-up.'}
$fresh = Call $operator "$path/draft" 200 $edit 'PATCH'
if ($fresh.state -ne 'PENDING' -or $fresh.revision -ne 2 -or $fresh.decidedAt -or $fresh.drafts.Count -ne 2 -or
    $fresh.drafts[1].body -ne $pending.drafts[0].body -or $fresh.enquiry.status -ne 'AWAITING_APPROVAL') { throw 'Draft did not return to review as an immutable revision.' }
Call $reviewer "$path/decisions" 409 @{version=$pending.version;revision=1;decision='APPROVE'} 'POST'

# Replay two approvals against the same version and revision using the same authenticated session cookie.
$csrf = Invoke-RestMethod "$api/auth/csrf" -WebSession $reviewer
$cookie = $reviewer.Cookies.GetCookieHeader([uri]'http://localhost:5173/')
$approve = @{version=$fresh.version;revision=$fresh.revision;decision='APPROVE';comment='Verified wording.'} | ConvertTo-Json -Compress
$client = [System.Net.Http.HttpClient]::new()
try {
    $tasks = @(1..2 | ForEach-Object {
        $request = [System.Net.Http.HttpRequestMessage]::new('POST', "$api$path/decisions")
        $request.Headers.Add($csrf.headerName,$csrf.token)
        $request.Headers.Add('Cookie',$cookie)
        $request.Content = [System.Net.Http.StringContent]::new($approve,[Text.Encoding]::UTF8,'application/json')
        $client.SendAsync($request)
    })
    $codes = @($tasks | ForEach-Object { [int]$_.GetAwaiter().GetResult().StatusCode } | Sort-Object)
    if (($codes -join ',') -ne '200,409') { throw "Concurrent decision returned $($codes -join ',')." }
} finally { $client.Dispose() }

$approved = Call $reviewer $path
if ($approved.state -ne 'APPROVED' -or $approved.enquiry.status -ne 'APPROVED' -or
    @($approved.history | Where-Object action -eq 'APPROVED').Count -ne 1 -or !$approved.decidedAt) { throw 'Approval was not recorded exactly once.' }
Call $operator "$path/draft" 409 @{version=$approved.version;revision=2;subject='After decision';body='After decision'} 'PATCH'
if ($pending.id -notin (Call $reviewer "$north/approvals?state=APPROVED").id) { throw 'Approved queue omitted the review.' }

$reject = New-Review 'Rejection'
$rejected = Call $reviewer "$north/approvals/$($reject.id)/decisions" 200 @{
    version=$reject.version;revision=$reject.revision;decision='REJECT';comment='Revise the support approach outside this review.'
} 'POST'
if ($rejected.state -ne 'REJECTED' -or $rejected.enquiry.status -ne 'PENDING' -or !$rejected.decidedAt) { throw 'Rejection did not return the case to triage.' }
if ($reject.id -notin (Call $reviewer "$north/approvals?state=REJECTED").id) { throw 'Rejected queue omitted the review.' }

$events = (Call $operator "$north/audit-events").event
foreach ($name in 'APPROVAL_SUBMITTED','APPROVAL_REVISION_REQUESTED','APPROVAL_DRAFT_EDITED','APPROVAL_APPROVED','APPROVAL_REJECTED') {
    if ($name -notin $events) { throw "Missing audit event $name." }
}
$openapi = Invoke-RestMethod 'http://localhost:8080/v3/api-docs'
if (!$openapi.paths.'/api/v1/orgs/{orgId}/approvals/{id}/decisions') { throw 'Approval decision missing from Swagger.' }
Write-Output 'Passed review states, revision history, evidence, authorization, CSRF, tenant isolation, concurrent decisions, enquiry transitions, audit and Swagger.'
