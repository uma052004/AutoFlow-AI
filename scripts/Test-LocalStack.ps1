$ErrorActionPreference = 'Stop'
$base = 'http://localhost:5173'
$api = "$base/api/v1"
$demo = (Get-Content -LiteralPath .env | Where-Object { $_ -match '^DEMO_PASSWORD=' } | Select-Object -First 1) -replace '^DEMO_PASSWORD=', ''
if (!$demo) { throw 'Set DEMO_PASSWORD in .env first.' }

function Assert-Status($response, [int]$expected) {
    if ([int]$response.StatusCode -ne $expected) {
        $uri = $response.BaseResponse.RequestMessage.RequestUri
        throw "$uri returned HTTP $($response.StatusCode). Expected $expected."
    }
}

function Invoke-CsrfPost($session, $path, $body = $null) {
    $csrf = Invoke-RestMethod "$api/auth/csrf" -WebSession $session
    Invoke-WebRequest "$api$path" -WebSession $session -Method Post -SkipHttpErrorCheck -Body $body -Headers @{
        $csrf.headerName = $csrf.token
    }
}

function Open-Workspace($email) {
    $session = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
    $response = Invoke-CsrfPost $session '/auth/login' @{ email = $email; password = $demo }
    Assert-Status $response 204
    return $session
}

function Invoke-EnquiryWrite($session, $path, $method, $body, $key = '') {
    $csrf = Invoke-RestMethod "$api/auth/csrf" -WebSession $session
    $headers = @{ $csrf.headerName = $csrf.token }
    if ($key) { $headers['Idempotency-Key'] = $key }
    Invoke-WebRequest "$api$path" -WebSession $session -Method $method -SkipHttpErrorCheck `
        -ContentType 'application/json' -Body ($body | ConvertTo-Json -Compress) -Headers $headers
}

Assert-Status (Invoke-WebRequest $base) 200
Assert-Status (Invoke-WebRequest 'http://localhost:8080/actuator/health/liveness') 200
Assert-Status (Invoke-WebRequest 'http://localhost:8080/actuator/health/readiness') 200
Assert-Status (Invoke-WebRequest 'http://localhost:8080/swagger-ui/index.html') 200
$openapi = Invoke-RestMethod 'http://localhost:8080/v3/api-docs'
if (!$openapi.paths.'/api/v1/me') { throw 'Expected workspace endpoints in OpenAPI.' }
Assert-Status (Invoke-WebRequest "$api/me" -SkipHttpErrorCheck) 401
Assert-Status (Invoke-WebRequest "$api/auth/login" -Method Post -SkipHttpErrorCheck) 403

$operator = Open-Workspace 'operator@example.test'
$reviewer = Open-Workspace 'reviewer@example.test'
$operatorId = (Invoke-RestMethod "$api/me" -WebSession $operator).memberships[0].organizationId
$reviewerId = (Invoke-RestMethod "$api/me" -WebSession $reviewer).memberships[0].organizationId
if ($operatorId -eq $reviewerId) { throw 'Expected separate synthetic tenants.' }

Assert-Status (Invoke-WebRequest "$api/orgs/$operatorId" -WebSession $operator) 200
Assert-Status (Invoke-WebRequest "$api/orgs/$reviewerId" -WebSession $reviewer) 200
Assert-Status (Invoke-WebRequest "$api/orgs/$reviewerId" -WebSession $operator -SkipHttpErrorCheck) 404
Assert-Status (Invoke-WebRequest "$api/orgs/$operatorId" -WebSession $reviewer -SkipHttpErrorCheck) 404
Assert-Status (Invoke-CsrfPost $operator "/orgs/$operatorId/selection") 204
$events = Invoke-RestMethod "$api/orgs/$operatorId/audit-events" -WebSession $operator
if ('WORKSPACE_SELECTED' -notin $events.event) { throw 'Expected workspace selection audit event.' }
Assert-Status (Invoke-WebRequest "$api/orgs/$reviewerId/audit-events" -WebSession $reviewer -SkipHttpErrorCheck) 403

$north = "/orgs/$operatorId"
$harbor = "/orgs/$reviewerId"
$before = Invoke-RestMethod "$api$north/overview" -WebSession $operator
$south = Invoke-RestMethod "$api$harbor/overview" -WebSession $reviewer
$northExamples = (Invoke-RestMethod "$api$north/enquiries?q=Demo%20Customer" -WebSession $operator).items
$southExamples = (Invoke-RestMethod "$api$harbor/enquiries?q=Demo%20Customer" -WebSession $reviewer).items
if ($before.activity.Count -ne 7 -or $south.activity.Count -ne 7 -or
    !($northExamples | Where-Object synthetic) -or !($southExamples | Where-Object synthetic)) {
    throw 'Expected a seven-day overview and labeled demo data in both tenants.'
}
Assert-Status (Invoke-WebRequest "$api$north/enquiries" -SkipHttpErrorCheck) 401
Assert-Status (Invoke-WebRequest "$api$north/overview" -WebSession $reviewer -SkipHttpErrorCheck) 404
Assert-Status (Invoke-WebRequest "$api$harbor/enquiries" -WebSession $operator -SkipHttpErrorCheck) 404

$department = (Invoke-RestMethod "$api$north/departments" -WebSession $operator)[0]
$otherDepartment = (Invoke-RestMethod "$api$harbor/departments" -WebSession $reviewer)[0]
$key = [Guid]::NewGuid().ToString()
$body = @{
    customerName = 'Smoke Customer'; customerEmail = 'smoke@example.test'
    subject = "[Smoke] $key"; message = 'Synthetic test request.'
    source = 'WEB'; category = 'BILLING'; priority = 'HIGH'; departmentId = $department.id
}
Assert-Status (Invoke-EnquiryWrite $reviewer "$harbor/enquiries" 'POST' $body $key) 403
$body.departmentId = $otherDepartment.id
Assert-Status (Invoke-EnquiryWrite $operator "$north/enquiries" 'POST' $body $key) 400
$body.departmentId = $department.id
$bad = $body.Clone(); $bad.customerEmail = 'invalid'
Assert-Status (Invoke-EnquiryWrite $operator "$north/enquiries" 'POST' $bad $key) 400
$created = Invoke-EnquiryWrite $operator "$north/enquiries" 'POST' $body $key
Assert-Status $created 201
$item = $created.Content | ConvertFrom-Json
$record = "$north/enquiries/$($item.enquiry.id)"
$replayed = (Invoke-EnquiryWrite $operator "$north/enquiries" 'POST' $body $key).Content | ConvertFrom-Json
if ($replayed.enquiry.id -ne $item.enquiry.id) { throw 'Idempotent replay created a duplicate enquiry.' }
$changed = $body.Clone(); $changed.subject = 'Different request'
Assert-Status (Invoke-EnquiryWrite $operator "$north/enquiries" 'POST' $changed $key) 409
Assert-Status (Invoke-WebRequest "$api$record" -WebSession $operator) 200
Assert-Status (Invoke-WebRequest "$api$record" -WebSession $reviewer -SkipHttpErrorCheck) 404
Assert-Status (Invoke-WebRequest "$api$harbor/enquiries/$($item.enquiry.id)" -WebSession $reviewer -SkipHttpErrorCheck) 404
$query = Invoke-RestMethod "$api$north/enquiries?q=$key&category=BILLING&priority=HIGH&source=WEB&size=1" -WebSession $operator
if ($query.total -ne 1 -or $query.items[0].id -ne $item.enquiry.id) { throw 'Unexpected filtered inbox.' }
$secondPage = Invoke-RestMethod "$api$north/enquiries?q=$key&page=2&size=1" -WebSession $operator
if ($secondPage.items.Count -ne 0) { throw 'Pagination returned a duplicate row.' }

$update = @{ status = 'PROCESSING'; version = $item.version }
Assert-Status (Invoke-EnquiryWrite $reviewer "$record/status" 'PATCH' $update) 404
Assert-Status (Invoke-EnquiryWrite $reviewer "$harbor/enquiries/$($southExamples[0].id)/status" 'PATCH' $update) 403
Assert-Status (Invoke-EnquiryWrite $operator "$record/status" 'PATCH' @{ status = 'AWAITING_APPROVAL'; version = $item.version }) 409
Assert-Status (Invoke-EnquiryWrite $operator "$record/status" 'PATCH' $update) 200
Assert-Status (Invoke-EnquiryWrite $operator "$record/status" 'PATCH' $update) 409
$saved = Invoke-RestMethod "$api$record" -WebSession $operator
if ($saved.enquiry.status -ne 'PROCESSING' -or 'ENQUIRY_STATUS_CHANGED' -notin $saved.activity.event) { throw 'Status or activity history did not persist.' }
$after = Invoke-RestMethod "$api$north/overview" -WebSession $operator
$southAfter = Invoke-RestMethod "$api$harbor/overview" -WebSession $reviewer
if ($after.total -ne ($before.total + 1) -or $south.total -ne $southAfter.total) { throw 'Overview totals were not tenant-scoped.' }

Assert-Status (Invoke-CsrfPost $operator '/auth/logout') 204
Assert-Status (Invoke-WebRequest "$api/me" -WebSession $operator -SkipHttpErrorCheck) 401

$sql = @"
SET ROLE autoflow_app;
SELECT count(*) FROM organizations;
SELECT count(*) FROM enquiries;
BEGIN;
SELECT set_config('autoflow.org_id', '$operatorId', true) IS NOT NULL;
SELECT count(*) FROM organizations;
SELECT count(*) FROM enquiries WHERE org_id <> '$operatorId';
COMMIT;
SELECT count(*) FROM organizations;
SELECT count(*) FROM enquiries;
SELECT NOT has_table_privilege(current_user, 'audit_events', 'UPDATE')
   AND NOT has_table_privilege(current_user, 'audit_events', 'DELETE')
   AND NOT has_table_privilege(current_user, 'users', 'SELECT');
"@
$rows = $sql | docker compose exec -T db psql -U postgres -d autoflow -v ON_ERROR_STOP=1 -qAt
if ($LASTEXITCODE -ne 0 -or ($rows -join ',') -ne '0,0,t,1,0,0,0,t') {
    throw "RLS or runtime privilege checks failed. Received $($rows -join ',')."
}
$vector = docker compose exec -T db psql -U postgres -d autoflow -qAtc "SELECT extversion FROM pg_extension WHERE extname = 'vector'"
if ($LASTEXITCODE -ne 0 -or !$vector) { throw 'pgvector extension is unavailable.' }
docker compose exec -T ai python -c "from urllib.request import urlopen; assert urlopen('http://127.0.0.1:8000/health/ready').status == 200"
if ($LASTEXITCODE -ne 0) { throw 'AI service is unhealthy.' }
Write-Output 'Passed health, Swagger, CSRF, sessions, two-tenant RBAC and RLS, enquiry validation, idempotency, search, pagination, status history, overview and audit.'
