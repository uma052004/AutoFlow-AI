\set ON_ERROR_STOP on
BEGIN;
SET LOCAL TIME ZONE 'Asia/Kolkata';

-- Fixed identifiers intentionally overlap across tenants for composite-join checks.
CREATE FUNCTION pg_temp.fixture_id(value integer) RETURNS uuid LANGUAGE sql IMMUTABLE
AS 'SELECT (''f1000000-0000-4000-8000-'' || lpad(value::text,12,''0''))::uuid';
CREATE FUNCTION pg_temp.assert_fixture(label text, condition boolean) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
    IF condition IS DISTINCT FROM true THEN RAISE EXCEPTION 'FAIL %', label; END IF;
    RAISE NOTICE 'PASS %', label;
END;
$$;

INSERT INTO organizations(id,slug,name) VALUES
    (pg_temp.fixture_id(10),'analytics-step1-alpha','Analytics fixture Alpha'),
    (pg_temp.fixture_id(20),'analytics-step1-beta','Analytics fixture Beta');
INSERT INTO users(id,email,password_hash) VALUES
    (pg_temp.fixture_id(1),'analytics-step1@example.test','disabled-fixture');
INSERT INTO memberships(org_id,user_id) VALUES
    (pg_temp.fixture_id(10),pg_temp.fixture_id(1)),(pg_temp.fixture_id(20),pg_temp.fixture_id(1));
INSERT INTO membership_roles(org_id,user_id,role) VALUES
    (pg_temp.fixture_id(10),pg_temp.fixture_id(1),'AUDITOR'),
    (pg_temp.fixture_id(20),pg_temp.fixture_id(1),'OPERATOR');

INSERT INTO enquiries(org_id,id,created_by,customer_name,customer_email,subject,message,source,category,priority,status,synthetic,created_at,updated_at)
SELECT pg_temp.fixture_id(tenant),pg_temp.fixture_id(record),pg_temp.fixture_id(1),'Analytics fixture',
       'fixture@example.test','Analytics fixture','Fixture only','WEB',category,'NORMAL',status,true,created,created
FROM (VALUES
    (10,101,'BILLING','RESOLVED','2001-03-04 00:00Z'::timestamptz),
    (10,102,'GENERAL','PENDING','2001-03-05 00:00Z'),
    (10,103,'GENERAL','RESOLVED','2001-03-03 18:00Z'),
    (10,104,'GENERAL','RESOLVED','2001-03-04 03:00Z'),
    (10,105,'BILLING','PROCESSING','2001-03-04 23:59:59.999999Z'),
    (20,101,'ACCOUNT','PENDING','2001-03-04 10:00Z')
) fixture(tenant,record,category,status,created);

INSERT INTO workflow_runs(org_id,id,enquiry_id,created_by,request_key,state,created_at,started_at,finished_at)
SELECT pg_temp.fixture_id(tenant),pg_temp.fixture_id(record),pg_temp.fixture_id(enquiry),pg_temp.fixture_id(1),
       pg_temp.fixture_id(record),state,created,started,finished
FROM (VALUES
    (10,201,101,'SUCCEEDED','2001-03-04 00:00Z'::timestamptz,'2001-03-04 00:01Z'::timestamptz,'2001-03-04 00:05Z'::timestamptz),
    (10,202,101,'FAILED','2001-03-03 23:00Z',NULL,'2001-03-04 23:59Z'),
    (10,203,105,'RUNNING','2001-03-04 23:59:59.999999Z','2001-03-04 23:59:59.999999Z',NULL),
    (10,204,104,'QUEUED','2001-03-04 12:00Z',NULL,NULL),
    (10,205,102,'SUCCEEDED','2001-03-04 23:58Z','2001-03-04 23:59Z','2001-03-05 00:00Z'),
    (20,201,101,'FAILED','2001-03-04 00:00Z','2001-03-04 00:01Z','2001-03-04 00:03Z')
) fixture(tenant,record,enquiry,state,created,started,finished);

INSERT INTO workflow_steps(org_id,run_id,attempt,agent,status,duration_ms,updated_at)
SELECT pg_temp.fixture_id(tenant),pg_temp.fixture_id(run),attempt,agent,status,duration,changed
FROM (VALUES
    (10,201,1,'classification','FAILED',0,'2001-03-04 00:02Z'::timestamptz),
    (10,201,2,'classification','SUCCEEDED',42,'2001-03-04 00:03Z'),
    (10,201,2,'response','SKIPPED',0,'2001-03-04 00:04Z'),
    (10,203,1,'classification','RUNNING',0,'2001-03-04 23:59:59.999999Z'),
    (10,205,1,'classification','SUCCEEDED',900,'2001-03-05 00:00Z'),
    (20,201,1,'classification','FAILED',0,'2001-03-04 00:02Z')
) fixture(tenant,run,attempt,agent,status,duration,changed);

INSERT INTO approval_requests(org_id,id,enquiry_id,submitted_by,state,revision,created_at,updated_at)
VALUES (pg_temp.fixture_id(10),pg_temp.fixture_id(201),pg_temp.fixture_id(101),pg_temp.fixture_id(1),
        'PENDING',3,'2001-03-04 00:05Z','2001-03-04 02:00Z');
INSERT INTO approval_drafts(org_id,approval_id,revision,author_id,recipient,subject,body,created_at)
SELECT pg_temp.fixture_id(10),pg_temp.fixture_id(201),revision,pg_temp.fixture_id(1),'fixture@example.test',
       'Fixture','Fixture',created FROM (VALUES (1,'2001-03-04 00:05Z'::timestamptz),
    (2,'2001-03-04 01:00Z'),(3,'2001-03-04 02:00Z')) draft(revision,created);
SET CONSTRAINTS ALL IMMEDIATE;
INSERT INTO approval_events(org_id,approval_id,revision,actor_id,action,occurred_at)
SELECT pg_temp.fixture_id(10),pg_temp.fixture_id(201),revision,pg_temp.fixture_id(1),action,occurred
FROM (VALUES (1,'SUBMITTED','2001-03-04 00:05Z'::timestamptz),(1,'REVISION_REQUESTED','2001-03-04 00:15Z'),
    (2,'DRAFT_EDITED','2001-03-04 01:00Z'),(2,'REVISION_REQUESTED','2001-03-04 01:20Z'),
    (3,'DRAFT_EDITED','2001-03-04 02:00Z')) event(revision,action,occurred);

INSERT INTO audit_events(org_id,actor_id,event_name,enquiry_id,previous_status,next_status,occurred_at)
SELECT pg_temp.fixture_id(10),pg_temp.fixture_id(1),event,pg_temp.fixture_id(enquiry),old,new,occurred
FROM (VALUES
    ('ENQUIRY_STATUS_CHANGED',101,'PENDING','RESOLVED','2001-03-04 01:00Z'::timestamptz),
    ('ENQUIRY_STATUS_CHANGED',101,'RESOLVED','PENDING','2001-03-04 01:05Z'),
    ('ENQUIRY_STATUS_CHANGED',101,'PENDING','RESOLVED','2001-03-04 01:10Z'),
    ('ENQUIRY_STATUS_CHANGED',103,'PENDING','RESOLVED','2001-03-03 19:00Z'),
    ('ENQUIRY_STATUS_CHANGED',103,'RESOLVED','PENDING','2001-03-04 01:05Z'),
    ('ENQUIRY_STATUS_CHANGED',103,'PENDING','RESOLVED','2001-03-04 01:10Z'),
    ('ENQUIRY_CREATED',104,NULL,'RESOLVED','2001-03-04 03:00Z')
) transition(event,enquiry,old,new,occurred);

SET LOCAL ROLE autoflow_app;
SELECT pg_temp.assert_fixture('Missing tenant context fails closed across all metric sources',
    NOT EXISTS(SELECT FROM enquiries) AND NOT EXISTS(SELECT FROM workflow_runs)
    AND NOT EXISTS(SELECT FROM workflow_steps) AND NOT EXISTS(SELECT FROM approval_requests)
    AND NOT EXISTS(SELECT FROM approval_drafts) AND NOT EXISTS(SELECT FROM approval_events)
    AND NOT EXISTS(SELECT FROM audit_events));
SELECT set_config('autoflow.org_id',pg_temp.fixture_id(10)::text,true),set_config('autoflow.user_id',pg_temp.fixture_id(1)::text,true);

SELECT pg_temp.assert_fixture('UTC half-open intake boundaries, bucket and current status',
    (SELECT count(*)=3 AND count(*) FILTER (WHERE status='RESOLVED')=2
            AND count(*) FILTER (WHERE category='BILLING')=2
            AND bool_and((created_at AT TIME ZONE 'UTC')::date=DATE '2001-03-04')
     FROM enquiries WHERE created_at >= '2001-03-04 00:00Z' AND created_at < '2001-03-05 00:00Z'));

SELECT pg_temp.assert_fixture('Workflow creation cohort has four distinct runs and their current states',
    (SELECT count(*)=4 AND count(*) FILTER (WHERE state='SUCCEEDED')=2
        AND count(*) FILTER (WHERE state='RUNNING')=1 AND count(*) FILTER (WHERE state='QUEUED')=1
     FROM workflow_runs WHERE created_at >= '2001-03-04 00:00Z' AND created_at < '2001-03-05 00:00Z'));

SELECT pg_temp.assert_fixture('Workflow completion rate uses terminal runs and timing excludes missing starts',
    (SELECT count(*)=2 AND count(*) FILTER (WHERE state='SUCCEEDED')=1
        AND count(started_at)=1
        AND avg(extract(epoch FROM finished_at-started_at)*1000)=240000
        AND avg(extract(epoch FROM started_at-created_at)*1000)=60000
     FROM workflow_runs WHERE finished_at >= '2001-03-04 00:00Z' AND finished_at < '2001-03-05 00:00Z'
        AND state IN ('SUCCEEDED','FAILED')));

SELECT pg_temp.assert_fixture('Agent retries are distinct and failed, running and skipped timings are excluded',
    (SELECT count(*)=4 AND count(*) FILTER (WHERE status='SUCCEEDED')=1
        AND count(*) FILTER (WHERE status='FAILED')=1 AND count(*) FILTER (WHERE status='SKIPPED')=1
        AND count(*) FILTER (WHERE status='RUNNING')=1
        AND avg(duration_ms) FILTER (WHERE status='SUCCEEDED')=42
     FROM workflow_steps WHERE updated_at >= '2001-03-04 00:00Z' AND updated_at < '2001-03-05 00:00Z'));

SELECT pg_temp.assert_fixture('Pending review retains prior revision decisions and exact draft durations',
    (SELECT count(*)=1 FROM approval_requests WHERE state='PENDING' AND revision=3 AND decided_at IS NULL)
    AND (SELECT count(*)=2 AND avg(extract(epoch FROM e.occurred_at-d.created_at)*1000)=900000
         FROM approval_events e JOIN approval_drafts d USING(org_id,approval_id,revision)
         WHERE e.action IN ('APPROVED','REJECTED','REVISION_REQUESTED')
         AND e.occurred_at >= '2001-03-04 00:00Z' AND e.occurred_at < '2001-03-05 00:00Z'));

WITH first_resolution AS (
    SELECT org_id,enquiry_id,min(occurred_at) AS resolved_at FROM audit_events
    WHERE event_name='ENQUIRY_STATUS_CHANGED' AND next_status='RESOLVED'
      AND previous_status IS DISTINCT FROM 'RESOLVED' GROUP BY org_id,enquiry_id
)
SELECT pg_temp.assert_fixture('First resolution precedes date selection and excludes reopened and seeded duplicates',
    (SELECT count(*)=1 AND avg(extract(epoch FROM r.resolved_at-e.created_at)*1000)=3600000
     FROM first_resolution r JOIN enquiries e ON (e.org_id,e.id)=(r.org_id,r.enquiry_id)
     WHERE r.resolved_at >= '2001-03-04 00:00Z' AND r.resolved_at < '2001-03-05 00:00Z'
       AND r.resolved_at>=e.created_at));

SELECT set_config('autoflow.org_id',pg_temp.fixture_id(20)::text,true);
SELECT pg_temp.assert_fixture('Second tenant sees only its own metrics despite shared business IDs',
    (SELECT count(*)=1 AND bool_and(org_id=pg_temp.fixture_id(20)) FROM enquiries)
    AND (SELECT count(*)=1 AND bool_and(state='FAILED') FROM workflow_runs)
    AND (SELECT count(*)=1 FROM workflow_steps)
    AND NOT EXISTS(SELECT FROM approval_requests) AND NOT EXISTS(SELECT FROM audit_events));
SELECT pg_temp.assert_fixture('No eligible samples yields zero counts and null averages and rates',
    (SELECT count(*)=0 AND avg(duration_ms) IS NULL
        AND count(*) FILTER (WHERE status='SUCCEEDED')::numeric /
            nullif(count(*) FILTER (WHERE status IN ('SUCCEEDED','FAILED')),0) IS NULL
     FROM workflow_steps WHERE updated_at >= '2001-03-05 00:00Z'));

ROLLBACK;
SELECT 1 / CASE WHEN NOT EXISTS (
    SELECT FROM organizations WHERE slug IN ('analytics-step1-alpha','analytics-step1-beta')
) THEN 1 ELSE 0 END AS rollback_verified;
