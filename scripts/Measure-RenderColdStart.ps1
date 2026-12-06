param([string]$Image = 'autoflow-render:free-candidate')
$ErrorActionPreference = 'Stop'

$settings = @{}
foreach ($line in Get-Content -LiteralPath .env.neon) {
    if ($line -match '^([A-Z_]+)=(.*)$') {
        $settings[$Matches[1]] = $Matches[2].Trim().Trim('"').Trim("'")
    }
}
$env:DB_URL = $settings.NEON_JDBC_URL
$env:DB_OWNER_PASSWORD = $settings.NEON_DB_OWNER_PASSWORD
$env:DB_APP_PASSWORD = $settings.NEON_DB_APP_PASSWORD
$env:AI_INTERNAL_TOKEN = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
$trialNames = @('autoflow-render-smoke', 'autoflow-render-cold-2', 'autoflow-render-cold-3')

function Read-Stages($name) {
    $patterns = 'Startup processes launched|FastAPI readiness observed|Spring readiness observed|Starting AutoFlowApplication|Tomcat initialized|HikariPool-1 - Start completed|Successfully validated \d+ migrations|Schema .* up to date|Started AutoFlowApplication|SQL State\s*:\s*\w+|SSLHandshakeException: Remote host terminated the handshake|AOT cache[^\r\n]{0,40}|AutoFlow startup failed|exited with status \d+'
    foreach ($line in (docker logs --timestamps $name 2>&1)) {
        if ("$line" -match $patterns) {
            $stage = $Matches[0] -replace 'Schema .* up to date', 'Schema up to date'
            if ("$line" -match '^\d{4}-[^ ]+') { "$($Matches[0]) $stage" } else { $stage }
        }
    }
}

try {
    $trials = for ($i = 0; $i -lt $trialNames.Count; $i++) {
        $name = $trialNames[$i]
        $port = 19000 + $i
        $started = [DateTimeOffset]::UtcNow
        docker run -d --name $name --memory 512000000 --memory-swap 512000000 --cpus 0.1 `
            -p "127.0.0.1:${port}:10000" -e DB_URL -e DB_OWNER_PASSWORD -e DB_APP_PASSWORD -e AI_INTERNAL_TOKEN $Image | Out-Null
        if ($LASTEXITCODE) { throw "Could not start trial $name" }
        @{ Name = $name; Port = $port; Started = $started; Landing = $false; Finished = $false }
    }
    while ($trials | Where-Object { !$_.Finished }) {
        foreach ($trial in ($trials | Where-Object { !$_.Finished })) {
            $elapsed = [math]::Round(([DateTimeOffset]::UtcNow - $trial.Started).TotalSeconds, 1)
            if (!$trial.Landing) {
                $code = curl.exe -s --max-time 2 -o NUL -w '%{http_code}' "http://127.0.0.1:$($trial.Port)/"
                if ($code -eq '200') {
                    $trial.Landing = $true
                    "$($trial.Name) proxy available by ${elapsed}s"
                }
            }
            $code = curl.exe -s --max-time 2 -o NUL -w '%{http_code}' "http://127.0.0.1:$($trial.Port)/healthz"
            $state = docker inspect --format '{{.State.Status}} {{.State.ExitCode}} {{.State.OOMKilled}}' $trial.Name
            if ($code -eq '200' -or $state -like 'exited*' -or $elapsed -ge 480) {
                $trial.Finished = $true
                "$($trial.Name) readiness HTTP $code observed at ${elapsed}s ($state)"
                Read-Stages $trial.Name
                if ($state -like 'running*') {
                    docker exec $trial.Name sh -c 'cat /sys/fs/cgroup/memory.current /sys/fs/cgroup/memory.peak /sys/fs/cgroup/cpu.stat /sys/fs/cgroup/memory.events'
                }
                if ($trial.Name -ne 'autoflow-render-smoke' -or $code -ne '200') {
                    docker stop $trial.Name | Out-Null
                }
            }
        }
        if ($trials | Where-Object { !$_.Finished }) { Start-Sleep -Seconds 3 }
    }
} finally {
    Remove-Item Env:DB_URL,Env:DB_OWNER_PASSWORD,Env:DB_APP_PASSWORD,Env:AI_INTERNAL_TOKEN -ErrorAction SilentlyContinue
}
