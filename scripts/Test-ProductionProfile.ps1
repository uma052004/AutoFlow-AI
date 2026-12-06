$ErrorActionPreference = 'Stop'
$base = 'https://localhost:18443'
$composeArgs = @('--env-file','.env.production-smoke','-f','compose.production.yaml','-p','autoflow-production-smoke')

function Get-Response($path, $method = 'GET', $headers = @{}) {
    Invoke-WebRequest "$base$path" -Method $method -Headers $headers -SkipCertificateCheck -SkipHttpErrorCheck -TimeoutSec 8
}

function Assert-Check($condition, $name) {
    if (!$condition) { throw "FAIL $name" }
    Write-Output "PASS $name"
}

$redirect = curl.exe -sS --max-time 8 -o NUL -w '%{http_code} %{redirect_url}' 'http://localhost:18080/'
Assert-Check ($LASTEXITCODE -eq 0 -and $redirect -match '^308 https://localhost/') 'HTTP redirects to HTTPS'
$landingResponse = Get-Response '/'
Assert-Check ($landingResponse.StatusCode -eq 200 -and $landingResponse.Content -match '<title>AutoFlow AI</title>' -and
    $landingResponse.Headers.ContainsKey('Strict-Transport-Security')) 'HTTPS landing page and HSTS'

foreach ($path in '/v3/api-docs','/v3/api-docs.yaml','/swagger-ui/index.html','/actuator/health','/internal/v1/workflow-progress') {
    $response = Get-Response $path
    Assert-Check ($response.StatusCode -eq 404) "Private path blocked $path"
}
Assert-Check ((Get-Response '/api/v1/me').StatusCode -eq 401) 'Unauthenticated API request rejected'

$csrf = Get-Response '/api/v1/auth/csrf'
$cookie = $csrf.Headers['Set-Cookie'] -join ' '
Assert-Check ($csrf.StatusCode -eq 200 -and $cookie -match 'JSESSIONID=' -and $cookie -match 'Secure' -and
    $cookie -match 'HttpOnly' -and $cookie -match 'SameSite=Lax') 'Secure, HttpOnly and SameSite session cookie'
Assert-Check ((Get-Response '/api/v1/auth/login' POST).StatusCode -eq 403) 'CSRF required for login'

$login = 1..8 | ForEach-Object {
    (Get-Response '/api/v1/auth/login' POST @{'X-AutoFlow-Client-IP' = "192.0.2.$_"}).StatusCode
}
Assert-Check (429 -in $login) 'Login limit applies despite spoofed IP headers'

$workflow = '/api/v1/orgs/11111111-1111-4111-8111-111111111111/enquiries/22222222-2222-4222-8222-222222222222/runs'
$starts = 1..8 | ForEach-Object { (Get-Response $workflow POST).StatusCode }
Assert-Check (429 -in $starts) 'Workflow submission limit'

$sql = "SELECT (SELECT count(*) FROM users)=0 AND EXISTS(SELECT 1 FROM pg_extension WHERE extname='vector') AND (SELECT count(*) FROM flyway_schema_history WHERE success)=8;"
$schema = docker compose @composeArgs exec -T db psql -X -U postgres -d autoflow -qAtc $sql
Assert-Check ($LASTEXITCODE -eq 0 -and $schema -eq 't') 'Migrations, pgvector and disabled demo provisioning'

docker compose @composeArgs exec -T frontend nginx -t
Assert-Check ($LASTEXITCODE -eq 0) 'Nginx configuration'
docker compose @composeArgs exec -T ingress caddy validate --config /etc/caddy/Caddyfile
Assert-Check ($LASTEXITCODE -eq 0) 'Caddy configuration'
