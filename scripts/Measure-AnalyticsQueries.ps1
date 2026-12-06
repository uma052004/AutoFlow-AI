$ErrorActionPreference = 'Stop'
$org = 'f3000000-0000-4000-8000-000000000010'
$member = 'f3000000-0000-4000-8000-000000000001'
$source = Get-Content -Raw -LiteralPath backend/src/main/java/ai/autoflow/analytics/AnalyticsService.java
$queries = [regex]::Matches($source, '(?s)"""\s*((?:select |with first_resolution).*?)"""')
if ($queries.Count -ne 7) { throw 'Expected all seven analytics queries.' }

$seed = @"
BEGIN;
INSERT INTO organizations(id,slug,name) VALUES ('$org','analytics-query-benchmark','Analytics benchmark');
INSERT INTO users(id,email,password_hash) VALUES ('$member','analytics-benchmark@example.test','disabled-fixture');
INSERT INTO memberships(org_id,user_id) VALUES ('$org','$member');
INSERT INTO enquiries(org_id,id,created_by,customer_name,customer_email,subject,message,source,category,priority,status,synthetic,created_at)
SELECT '$org',md5('analytics-enquiry'||n)::uuid,'$member','Benchmark','benchmark@example.test',
       'Benchmark','Benchmark','WEB','GENERAL','NORMAL',CASE WHEN n<=5000 THEN 'RESOLVED' ELSE 'PENDING' END,
       true,'2000-01-01 00:00Z'::timestamptz+(n%365)*interval '1 day'
FROM generate_series(1,10000) n;
INSERT INTO workflow_runs(org_id,id,enquiry_id,created_by,request_key,state,created_at,started_at,finished_at)
SELECT e.org_id,md5('analytics-run'||n)::uuid,e.id,'$member',md5('analytics-request'||n)::uuid,
       CASE WHEN n%5=0 THEN 'FAILED' ELSE 'SUCCEEDED' END,
       e.created_at,e.created_at+interval '1 minute',e.created_at+interval '3 minutes'
FROM generate_series(1,5000) n JOIN enquiries e ON e.org_id='$org' AND e.id=md5('analytics-enquiry'||n)::uuid;
INSERT INTO workflow_steps(org_id,run_id,attempt,agent,status,duration_ms,updated_at)
SELECT r.org_id,r.id,1,agent,CASE WHEN r.state='FAILED' THEN 'FAILED' ELSE 'SUCCEEDED' END,50,r.finished_at
FROM workflow_runs r CROSS JOIN unnest(ARRAY['classification','extraction','retrieval','routing','response','validation']) agent
WHERE r.org_id='$org';
INSERT INTO approval_requests(org_id,id,enquiry_id,submitted_by,state,created_at,updated_at,decided_at)
SELECT org_id,id,enquiry_id,'$member','APPROVED',finished_at,finished_at+interval '1 hour',finished_at+interval '1 hour'
FROM workflow_runs WHERE org_id='$org' AND state='SUCCEEDED' ORDER BY id LIMIT 2500;
INSERT INTO approval_drafts(org_id,approval_id,revision,author_id,recipient,subject,body,created_at)
SELECT org_id,id,1,'$member','benchmark@example.test','Benchmark','Benchmark',created_at
FROM approval_requests WHERE org_id='$org';
SET CONSTRAINTS ALL IMMEDIATE;
INSERT INTO approval_events(org_id,approval_id,revision,actor_id,action,occurred_at)
SELECT org_id,id,1,'$member','APPROVED',decided_at FROM approval_requests WHERE org_id='$org';
INSERT INTO audit_events(org_id,actor_id,event_name,enquiry_id,previous_status,next_status,occurred_at)
SELECT org_id,'$member','ENQUIRY_STATUS_CHANGED',id,'PENDING','RESOLVED',created_at+interval '1 day'
FROM enquiries WHERE org_id='$org' AND status='RESOLVED';
ANALYZE enquiries,workflow_runs,workflow_steps,approval_requests,approval_drafts,approval_events,audit_events;
SET LOCAL ROLE autoflow_app;
SELECT set_config('autoflow.org_id','$org',true),set_config('autoflow.user_id','$member',true);
"@
$names = 'intake','first-resolution','workflow-created','workflow-completed','agent-attempts','approval-created','approval-decisions'
$plans = foreach ($window in @(@('30-day','2000-12-02'),@('366-day','2000-01-01'))) {
    for ($index = 0; $index -lt $queries.Count; $index++) {
        $query = $queries[$index].Groups[1].Value.Replace(':org',"'$org'::uuid").Replace(':from',"'$($window[1]) 00:00Z'::timestamptz").Replace(':until',"'2001-01-01 00:00Z'::timestamptz")
        "\echo $($window[0]) $($names[$index])"
        "EXPLAIN (ANALYZE, BUFFERS) $query;"
    }
}
($seed + [Environment]::NewLine + ($plans -join [Environment]::NewLine) + [Environment]::NewLine + 'ROLLBACK;') |
    docker compose exec -T db psql -X -v ON_ERROR_STOP=1 -qAt -U postgres -d autoflow
if ($LASTEXITCODE -ne 0) { throw 'Analytics query measurement failed.' }
