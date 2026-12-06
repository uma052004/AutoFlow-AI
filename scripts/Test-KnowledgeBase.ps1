$ErrorActionPreference = 'Stop'
$api = 'http://localhost:5173/api/v1'
$demo = (Get-Content -LiteralPath .env | Where-Object { $_ -match '^DEMO_PASSWORD=' } | Select-Object -First 1) -replace '^DEMO_PASSWORD=', ''

function Call($session, $path, [int]$expected = 200, $body = $null, $method = 'GET', $multipart = $false) {
    $argsMap = @{ Uri="$api$path"; Method=$method; TimeoutSec=15; SkipHttpErrorCheck=$true }
    if ($session) { $argsMap.WebSession=$session }
    if ($method -ne 'GET') {
        $csrf=Invoke-RestMethod "$api/auth/csrf" -WebSession $session -TimeoutSec 10
        $argsMap.Headers=@{ $csrf.headerName=$csrf.token; 'Idempotency-Key'=[guid]::NewGuid().ToString() }
        if ($multipart) { $argsMap.Form=$body }
        elseif ($path -eq '/auth/login') { $argsMap.Body=$body }
        elseif ($null -ne $body) { $argsMap.ContentType='application/json'; $argsMap.Body=$body | ConvertTo-Json -Compress }
    }
    $response=Invoke-WebRequest @argsMap
    if ($response.StatusCode -ne $expected) { throw "$method $path returned $($response.StatusCode); expected $expected." }
    if ($response.Content -and $expected -lt 400) { return $response.Content | ConvertFrom-Json }
}

function Login($email) {
    $session=[Microsoft.PowerShell.Commands.WebRequestSession]::new()
    $csrf=Invoke-RestMethod "$api/auth/csrf" -WebSession $session -TimeoutSec 10
    $response=Invoke-WebRequest "$api/auth/login" -WebSession $session -Method Post -SkipHttpErrorCheck -TimeoutSec 10 -Body @{email=$email; password=$demo} -Headers @{ $csrf.headerName=$csrf.token }
    if ($response.StatusCode -ne 204) { throw "Login returned $($response.StatusCode); expected 204." }
    return $session
}

function Wait-Document($session,$path,$id,$status) {
    for ($i=0; $i -lt 45; $i++) {
        $row=Call $session "$path/documents/$id"
        if ($row.document.status -eq $status) { return $row }
        if ($row.document.status -eq 'FAILED') { throw "Indexing failed with $($row.document.errorCode)." }
        Start-Sleep -Seconds 1
    }
    throw "Document did not reach $status."
}

$north=Login 'operator@example.test'
$harbor=Login 'reviewer@example.test'
$northOrg='/orgs/' + (Call $north '/me').memberships[0].organizationId
$harborOrg='/orgs/' + (Call $harbor '/me').memberships[0].organizationId
$n="$northOrg/knowledge"
$h="$harborOrg/knowledge"
$suffix=[guid]::NewGuid().ToString('N')
$term="ceruleanrefund$suffix"
$body=@{title="Refund evidence $suffix"; category='BILLING'; kind='POLICY'; text="$term duplicate refund invoice payment verification. Billing reviews invoice records before refund eligibility."; chunkSize=250; overlap=25}
Call $null "$n/documents" 401
Call $harbor "$h/documents" 403 $body 'POST'
Call $north "$n/documents" 400 @{title='Empty'; category='GENERAL'; kind='FAQ'; text=' '; chunkSize=250; overlap=25} 'POST'
$created=Call $north "$n/documents" 202 $body 'POST'
$id=$created.document.id
$failedId=$null
$folder=Join-Path (Resolve-Path frontend/node_modules).Path "knowledge-fixture-$suffix"
New-Item -ItemType Directory -Path $folder | Out-Null
try {
    Call $north "$n/documents" 409 $body 'POST'
    Call $harbor "$h/documents/$id" 404
    Call $harbor "$n/documents/$id" 404
    $ready=Wait-Document $north $n $id 'READY'
    if ($ready.text -notmatch $term -or $ready.document.chunkCount -lt 1 -or $ready.document.profile -notmatch '^mock-') {
        throw 'Expected a simulated indexed preview.'
    }
    $query=@{text=$term; topK=3; threshold=0.27}
    $search=Call $north "$n/search" 200 $query 'POST'
    if ($id -notin $search.hits.documentId) { throw 'Expected a matching vector result.' }
    $other=Call $harbor "$h/search" 200 $query 'POST'
    if ($id -in $other.hits.documentId) { throw 'Cross-tenant knowledge leaked.' }
    $irrelevant=Call $north "$n/search" 200 @{text='quasar amphora knapsack'; threshold=0.99} 'POST'
    if ($id -in $irrelevant.hits.documentId) { throw 'Irrelevant knowledge was returned.' }

    $record=Call $north "$northOrg/enquiries" 201 @{
        customerName='Knowledge Test'; customerEmail='knowledge@example.test'; source='WEB'; category='GENERAL'; priority='NORMAL'
        subject="$term duplicate refund invoice payment verification"; message="$term duplicate refund invoice payment verification. Invoice INV-2026-2049 USD 12 was charged twice."
    } 'POST'
    $queued=Call $north "$northOrg/enquiries/$($record.enquiry.id)/runs" 202 $null 'POST'
    $run=$null
    for ($i=0; $i -lt 40; $i++) {
        $run=Call $north "$northOrg/runs/$($queued.run.id)"
        if ($run.run.state -in 'SUCCEEDED','FAILED') { break }
        Start-Sleep -Seconds 1
    }
    if ($run.run.state -ne 'SUCCEEDED' -or $search.hits[0].chunkId -notin $run.run.result.response.citations) {
        throw "Workflow did not cite the indexed document. State $($run.run.state), error $($run.run.errorCode)."
    }

    $renamed=$body.Clone()
    $renamed.title="Updated $suffix"
    $renamed.text="Replacement content $suffix replacement warranty procedures."
    Call $north "$n/documents/$id" 202 $renamed 'PATCH' | Out-Null
    $updated=Wait-Document $north $n $id 'READY'
    if ($updated.text -ne $renamed.text) { throw 'Edited document preview is stale.' }
    $stale=Call $north "$n/search" 200 $query 'POST'
    if ($id -in $stale.hits.documentId) { throw 'Old embeddings remained searchable.' }
    Call $north "$n/documents/$id/reprocess" 202 $null 'POST' | Out-Null
    Wait-Document $north $n $id 'READY' | Out-Null

    $upload=@{title="Uploaded $suffix";category='GENERAL';kind='ARTICLE';chunkSize='250';overlap='25'}
    $file=Join-Path $folder 'unsupported.bin'
    Set-Content -LiteralPath $file -Value 'Unsupported file'
    $upload.file=Get-Item -LiteralPath $file
    Call $north "$n/documents/upload" 400 $upload 'POST' $true
    $file=Join-Path $folder 'corrupt.pdf'
    Set-Content -LiteralPath $file -Value "%PDF-1.7 damaged $suffix"
    $upload.file=Get-Item -LiteralPath $file
    $failed=Call $north "$n/documents/upload" 202 $upload 'POST' $true
    $failedId=$failed.document.id
    $bad=Wait-Document $north $n $failedId 'FAILED'
    if ($bad.document.errorCode -ne 'INVALID_OR_EMPTY_DOCUMENT') { throw 'Unexpected processing failure.' }

    $file=Join-Path $folder 'knowledge.md'
    Set-Content -LiteralPath $file -Value "# Markdown knowledge $suffix"
    $upload.file=Get-Item -LiteralPath $file
    $uploaded=Call $north "$n/documents/upload" 202 $upload 'POST' $true
    $uploadedId=$uploaded.document.id
    try {
        $preview=Wait-Document $north $n $uploadedId 'READY'
        if ($preview.text -notmatch 'Markdown knowledge') { throw 'Markdown extraction failed.' }
    } finally { Call $north "$n/documents/$uploadedId" 204 $null 'DELETE' }
} finally {
    if ($failedId) { Call $north "$n/documents/$failedId" 204 $null 'DELETE' }
    Call $north "$n/documents/$id" 204 $null 'DELETE'
}
Call $north "$n/documents/$id" 404
$deleted=Call $north "$n/search" 200 $query 'POST'
if ($id -in $deleted.hits.documentId) { throw 'Deleted chunks remained searchable.' }
$events=Call $north "$northOrg/audit-events"
if ('KNOWLEDGE_INDEXED' -notin $events.event -or 'KNOWLEDGE_DELETED' -notin $events.event) {
    throw 'Expected knowledge activity in the audit log.'
}
Write-Output 'Passed document upload, indexing, retrieval, workflow citations, edit, reprocessing, deletion, RBAC, isolation, failed processing and audit.'
