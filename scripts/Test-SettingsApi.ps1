param([switch]$Browser, [switch]$Restart)
$ErrorActionPreference = 'Stop'
$api = 'http://localhost:5173/api/v1'
$alpha = 'f5000000-0000-4000-8000-000000000010'
$beta = 'f5000000-0000-4000-8000-000000000020'
$first = 'f5000000-0000-4000-8000-000000000001'
$second = 'f5000000-0000-4000-8000-000000000002'
$third = 'f5000000-0000-4000-8000-000000000003'
$unverified = 'f5000000-0000-4000-8000-000000000004'
$firstEmail = 'settings-test-alpha@example.test'
$secondEmail = 'settings-test-beta@example.test'
$thirdEmail = 'settings-test-member@example.test'
$demo = (Get-Content -LiteralPath .env | Where-Object { $_ -match '^DEMO_PASSWORD=' } | Select-Object -First 1) -replace '^DEMO_PASSWORD=', ''

function Sql($statement) {
    $result = $statement | docker compose exec -T db psql -X -v ON_ERROR_STOP=1 -qAt -U postgres -d autoflow
    if ($LASTEXITCODE -ne 0) { throw 'Settings fixture SQL failed.' }
    $result
}
function Login($email) {
    $session = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
    $csrf = Invoke-RestMethod "$api/auth/csrf" -WebSession $session -TimeoutSec 15
    Invoke-WebRequest "$api/auth/login" -Method Post -WebSession $session -TimeoutSec 15 -Body @{
        email=$email; password=$demo
    } -Headers @{ $csrf.headerName=$csrf.token } | Out-Null
    $session
}
function Call($session, $path, [int]$expected = 200, $data = $null, $method = 'GET', [switch]$WithoutCsrf) {
    $options = @{ Uri="$api$path"; Method=$method; TimeoutSec=20; SkipHttpErrorCheck=$true }
    if ($session) { $options.WebSession=$session }
    if ($method -ne 'GET') {
        if (!$WithoutCsrf) {
            $csrf=Invoke-RestMethod "$api/auth/csrf" -WebSession $session -TimeoutSec 15
            $options.Headers=@{ $csrf.headerName=$csrf.token; 'Idempotency-Key'=[guid]::NewGuid().ToString() }
        }
        $options.ContentType='application/json'
        $options.Body=$data | ConvertTo-Json -Depth 6 -Compress
    }
    $response=Invoke-WebRequest @options
    if ($response.StatusCode -ne $expected) { throw "Expected HTTP $expected for $method $path. Got $($response.StatusCode). $($response.Content)" }
    if ($expected -in 200,201) { return ($response.Content | ConvertFrom-Json) }
}
function Assert-Case($condition,$label) {
    if (!$condition) { throw $label }
    Write-Output "PASS $label"
}

$a="/orgs/$alpha"
$b="/orgs/$beta"
$inserted=$false
try {
    Sql @"
BEGIN;
INSERT INTO organizations(id,slug,name) VALUES
('$alpha','settings-fixture-alpha','Settings fixture Alpha'),('$beta','settings-fixture-beta','Settings fixture Beta');
INSERT INTO users(id,email,password_hash,verified_at)
SELECT id::uuid,email,(SELECT password_hash FROM users WHERE email='operator@example.test'),verified
FROM (VALUES ('$first','$firstEmail',now()),('$second','$secondEmail',now()),('$third','$thirdEmail',now()),
('$unverified','settings-test-unverified@example.test',NULL)) AS fixture(id,email,verified);
INSERT INTO memberships(org_id,user_id) VALUES ('$alpha','$first'),('$alpha','$second'),('$beta','$second'),('$alpha','$unverified');
INSERT INTO membership_roles(org_id,user_id,role) VALUES
('$alpha','$first','OPERATOR'),('$alpha','$first','AUDITOR'),('$alpha','$second','OPERATOR'),('$beta','$second','ORG_ADMIN'),
('$alpha','$unverified','REQUESTER');
COMMIT;
"@ | Out-Null
    $inserted=$true
    $boot = Get-Content -Raw -LiteralPath scripts/Provision-FirstWorkspaceAdmin.sql
    $boot | docker compose exec -T db psql -X -qAt -U postgres -d autoflow -v workspace=settings-fixture-alpha -v "email=$firstEmail" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Explicit bootstrap failed.' }
    $boot | docker compose exec -T db psql -X -qAt -U postgres -d autoflow -v workspace=settings-fixture-alpha -v "email=$secondEmail" 2>&1 | Out-Null
    Assert-Case ($LASTEXITCODE -ne 0) 'Explicit first-admin provisioning succeeds once and refuses elevation when an admin exists'
    Assert-Case ((Sql "SELECT success FROM flyway_schema_history WHERE version='8';") -eq 't') 'Flyway V8 is recorded as applied on the existing database'
    $one=Login $firstEmail
    $two=Login $secondEmail
    $self=Login $thirdEmail
    Call $null "$a/settings" 401
    Call $two "$a/memberships" 403
    Call $one "$b/settings" 404
    Call $one "$a" 403 @{name='Unsafe';version=0} 'PATCH' -WithoutCsrf
    Assert-Case ((Call $two "$a/settings").name -eq 'Settings fixture Alpha') 'Anonymous, non-admin, foreign tenant and missing CSRF rejected; member profile readable'
    $renamed=Call $one $a 200 @{name='  Settings fixture Renamed  ';version=0} 'PATCH'
    Call $one $a 409 @{name='Stale';version=0} 'PATCH'
    Call $one $a 400 @{name='';version=1} 'PATCH'
    Assert-Case ($renamed.name -eq 'Settings fixture Renamed' -and (Call $one $a).name -eq $renamed.name) 'Rename is trimmed, versioned and visible through the established workspace API'

    Call $one "$a/memberships" 404 @{email='settings-test-unverified@example.test';roles=@('AUDITOR')} 'POST'
    Call $one "$a/memberships/$unverified" 404 @{roles=@('REQUESTER','AUDITOR');version=0} 'PATCH'
    Call $one "$a/memberships" 400 @{email=$thirdEmail;roles=@(0)} 'POST'
    $added=Call $one "$a/memberships" 201 @{email=$thirdEmail;roles=@('AUDITOR')} 'POST'
    Call $one "$a/memberships" 409 @{email=$thirdEmail;roles=@('AUDITOR')} 'POST'
    Call $one "$a/memberships/$third" 400 @{roles=@();version=0} 'PATCH'
    $inactive=Call $one "$a/memberships/$third" 200 @{active=$false;version=0} 'PATCH'
    Call $self "$a/settings" 404
    $active=Call $one "$a/memberships/$third" 200 @{active=$true;version=$inactive.version} 'PATCH'
    Assert-Case ($added.id -eq $third -and $active.active -and (Call $one "$a/memberships?size=1").hasMore) 'Membership eligibility, pagination, duplicate protection, deactivation and next-request revocation'

    $dept=Call $one "$a/departments" 201 @{name='Settings fixture desk'} 'POST'
    Call $one "$a/departments" 409 @{name=$dept.name} 'POST'
    Call $two "$b/departments/$($dept.id)" 404 @{active=$false;version=0} 'PATCH'
    $enquiryData=@{customerName='Settings fixture';customerEmail='customer@example.test';subject='Settings history';
        message='Fixture';source='WEB';category='GENERAL';priority='NORMAL';departmentId=$dept.id}
    $enquiry=Call $one "$a/enquiries" 201 $enquiryData 'POST'
    $dept=Call $one "$a/departments/$($dept.id)" 200 @{active=$false;version=0} 'PATCH'
    Call $one "$a/enquiries" 400 $enquiryData 'POST'
    $historical=Call $one "$a/enquiries/$($enquiry.enquiry.id)"
    Assert-Case (!$dept.active -and (Call $one "$a/settings/departments").items.Count -eq 1 -and
        $historical.enquiry.department -eq $dept.name) 'Department administration preserves historical references and rejects inactive assignments'
    Call $one "$a/departments/$($dept.id)" 200 @{name='Renamed fixture desk';active=$true;version=$dept.version} 'PATCH' | Out-Null

    $pref=Call $one '/me/preferences'
    $saved=Call $one '/me/preferences' 200 @{timezone='Asia/Kolkata';version=$pref.version} 'PATCH'
    Call $one '/me/preferences' 409 @{timezone=$null;version=$pref.version} 'PATCH'
    Call $one '/me/preferences' 400 @{timezone='Not/AZone';version=$saved.version} 'PATCH'
    Assert-Case ($saved.timezone -eq 'Asia/Kolkata' -and $null -eq (Call $two '/me/preferences').timezone) 'Personal timezone persists, validates enum values and stays account scoped'

    Call $one "$a/memberships/$first" 409 @{roles=@('OPERATOR','AUDITOR');version=1} 'PATCH'
    $secondAdmin=Call $one "$a/memberships/$second" 200 @{roles=@('ORG_ADMIN','OPERATOR');version=0} 'PATCH'
    $client=[System.Net.Http.HttpClient]::new()
    try {
        $requests=foreach ($case in @(@($one,$first,1),@($two,$second,$secondAdmin.version))) {
            $request=[System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::Patch,"$api$a/memberships/$($case[1])")
            $csrf=Invoke-RestMethod "$api/auth/csrf" -WebSession $case[0] -TimeoutSec 15
            $request.Headers.Add($csrf.headerName,$csrf.token)
            $request.Headers.Add('Cookie',$case[0].Cookies.GetCookieHeader([uri]$api))
            $request.Content=[System.Net.Http.StringContent]::new((@{roles=@('OPERATOR','AUDITOR');version=$case[2]} | ConvertTo-Json -Compress),
                [System.Text.Encoding]::UTF8,'application/json')
            $request
        }
        $pending=foreach ($request in $requests) { $client.SendAsync($request) }
        $statuses=@($pending | ForEach-Object { [int]$_.GetAwaiter().GetResult().StatusCode } | Sort-Object)
        Assert-Case (($statuses -join ',') -eq '200,409') 'Concurrent self-demotions allow one and transactionally reject the last-admin removal'
    } finally { $client.Dispose() }
    $remaining=Sql "SELECT user_id FROM membership_roles WHERE org_id='$alpha' AND role='ORG_ADMIN';"
    $admin=if($remaining -eq $first){$one}else{$two}
    $demoted=if($remaining -eq $first){$two}else{$one}
    Call $demoted "$a/memberships" 403
    Assert-Case ((Call $admin "$a/memberships").items.Count -eq 4) 'Revoked administration takes effect in the same authenticated session'
    $event=(Sql "SELECT id FROM audit_events WHERE org_id='$alpha' AND event_name='DEPARTMENT_CREATED' AND settings_resource_id='$($dept.id)';")
    $detail=Call $demoted "$a/audit-events/$event"
    $rolledBack=Sql "SELECT count(*) FROM audit_events WHERE org_id='$alpha' AND event_name='MEMBERSHIP_UPDATED';"
    Assert-Case ($detail.resourceType -eq 'DEPARTMENT' -and $detail.resourceId -eq $dept.id -and $rolledBack -eq '4') 'Settings audit targets are visible and failed mutations do not append audit events'

    $rls=Sql @"
SET ROLE autoflow_app;
SELECT NOT EXISTS(SELECT FROM user_preferences) AND NOT EXISTS(SELECT FROM memberships) AND NOT EXISTS(SELECT FROM departments);
BEGIN;
SELECT set_config('autoflow.org_id','$alpha',true) IS NOT NULL;
SELECT set_config('autoflow.user_id','$first',true) IS NOT NULL;
SELECT count(*)=1 AND bool_and(user_id='$first') FROM user_preferences;
SELECT NOT EXISTS(SELECT FROM memberships WHERE org_id='$beta');
COMMIT;
SELECT NOT EXISTS(SELECT FROM user_preferences) AND NOT EXISTS(SELECT FROM memberships);
"@
    Assert-Case (($rls -join ',') -eq 't,t,t,t,t,t') 'Runtime RLS fails closed and clears tenant and self scope on connection reuse'

    if ($Restart) {
        docker compose restart backend | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Backend restart failed.' }
        docker compose up -d --wait backend | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Backend did not become healthy.' }
        $one=Login $firstEmail
        Assert-Case ((Call $one "$a/settings").name -eq $renamed.name -and
            (Call $one '/me/preferences').timezone -eq 'Asia/Kolkata' -and
            (Sql "SELECT count(*) FROM membership_roles WHERE org_id='$alpha' AND role='ORG_ADMIN';") -eq '1') 'Settings and role changes survive backend restart'
    }
    if ($Browser) {
        if ($remaining -eq $first) {
            Sql "BEGIN; INSERT INTO memberships(org_id,user_id) VALUES('$beta','$first'); INSERT INTO membership_roles VALUES('$beta','$first','OPERATOR'); COMMIT;" | Out-Null
        }
        node scripts/Test-SettingsBrowser.mjs $alpha $beta $(if($remaining -eq $first){$firstEmail}else{$secondEmail}) $thirdEmail
        if ($LASTEXITCODE -ne 0) { throw 'Settings browser verification failed.' }
    }
    $spec=Invoke-RestMethod 'http://localhost:8080/v3/api-docs' -TimeoutSec 15
    foreach ($entry in @(
        @('/api/v1/orgs/{orgId}','patch'), @('/api/v1/orgs/{orgId}/settings','get'),
        @('/api/v1/orgs/{orgId}/memberships','get'), @('/api/v1/orgs/{orgId}/memberships','post'),
        @('/api/v1/orgs/{orgId}/memberships/{userId}','patch'), @('/api/v1/orgs/{orgId}/settings/departments','get'),
        @('/api/v1/orgs/{orgId}/departments','post'), @('/api/v1/orgs/{orgId}/departments/{departmentId}','patch'),
        @('/api/v1/me/preferences','get'), @('/api/v1/me/preferences','patch'))) {
        $operation=$spec.paths.($entry[0]).($entry[1])
        $success=if ($entry[1] -eq 'post') { '201' } else { '200' }
        if (!$operation.responses.$success.content.PSObject.Properties.Value.schema) { throw 'Missing Settings Swagger success schema.' }
    }
    if ('version' -notin $spec.components.schemas.SettingsDepartment.properties.PSObject.Properties.Name -or
        'version' -in $spec.components.schemas.Department.properties.PSObject.Properties.Name) {
        throw 'The Settings and existing enquiry department schemas must remain distinct.'
    }
    Write-Output 'PASS all ten Settings operations have accurate Swagger success schemas'
} finally {
    if ($inserted) {
        Sql @"
BEGIN;
DELETE FROM audit_events WHERE org_id IN ('$alpha','$beta');
DELETE FROM enquiries WHERE org_id IN ('$alpha','$beta');
DELETE FROM departments WHERE org_id IN ('$alpha','$beta');
DELETE FROM membership_roles WHERE org_id IN ('$alpha','$beta');
DELETE FROM memberships WHERE org_id IN ('$alpha','$beta');
DELETE FROM user_preferences WHERE user_id IN ('$first','$second','$third');
DELETE FROM users WHERE id IN ('$first','$second','$third','$unverified');
DELETE FROM organizations WHERE id IN ('$alpha','$beta');
COMMIT;
"@ | Out-Null
        Assert-Case ((Sql "SELECT count(*) FROM organizations WHERE id IN ('$alpha','$beta');") -eq '0') 'Temporary Settings fixture rows removed'
    }
}
