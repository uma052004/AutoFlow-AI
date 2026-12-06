ALTER TABLE enquiries DROP CONSTRAINT enquiries_status_check;
ALTER TABLE enquiries ADD CONSTRAINT enquiries_status_check
    CHECK (status IN ('PENDING','PROCESSING','AWAITING_APPROVAL','APPROVED','RESOLVED'));

ALTER TABLE workflow_runs ADD CONSTRAINT workflow_run_enquiry_key UNIQUE (org_id,id,enquiry_id);

CREATE TABLE approval_requests (
    org_id uuid NOT NULL,
    id uuid NOT NULL,
    enquiry_id uuid NOT NULL,
    submitted_by uuid NOT NULL,
    state text NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING','APPROVED','REJECTED','REVISION_REQUESTED')),
    revision int NOT NULL DEFAULT 1 CHECK (revision > 0),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    decided_at timestamptz,
    PRIMARY KEY (org_id,id),
    FOREIGN KEY (org_id,id,enquiry_id) REFERENCES workflow_runs(org_id,id,enquiry_id),
    FOREIGN KEY (org_id,submitted_by) REFERENCES memberships(org_id,user_id),
    CHECK ((state='PENDING')=(decided_at IS NULL))
);
CREATE UNIQUE INDEX approval_open_enquiry ON approval_requests(org_id,enquiry_id)
    WHERE state IN ('PENDING','REVISION_REQUESTED');
CREATE INDEX approval_queue ON approval_requests(org_id,state,updated_at DESC,id);

CREATE TABLE approval_drafts (
    org_id uuid NOT NULL,
    approval_id uuid NOT NULL,
    revision int NOT NULL CHECK (revision > 0),
    author_id uuid NOT NULL,
    recipient varchar(254) NOT NULL,
    subject varchar(180) NOT NULL,
    body varchar(2500) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (org_id,approval_id,revision),
    FOREIGN KEY (org_id,approval_id) REFERENCES approval_requests(org_id,id),
    FOREIGN KEY (org_id,author_id) REFERENCES memberships(org_id,user_id)
);
ALTER TABLE approval_requests ADD CONSTRAINT approval_current_draft
    FOREIGN KEY (org_id,id,revision) REFERENCES approval_drafts(org_id,approval_id,revision)
    DEFERRABLE INITIALLY DEFERRED;

CREATE TABLE approval_events (
    org_id uuid NOT NULL,
    id uuid DEFAULT gen_random_uuid(),
    approval_id uuid NOT NULL,
    revision int NOT NULL,
    actor_id uuid NOT NULL,
    action text NOT NULL CHECK (action IN ('SUBMITTED','DRAFT_EDITED','APPROVED','REJECTED','REVISION_REQUESTED')),
    comment varchar(1000),
    occurred_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (org_id,id),
    FOREIGN KEY (org_id,approval_id,revision) REFERENCES approval_drafts(org_id,approval_id,revision),
    FOREIGN KEY (org_id,actor_id) REFERENCES memberships(org_id,user_id)
);
CREATE UNIQUE INDEX one_decision_per_draft ON approval_events(org_id,approval_id,revision)
    WHERE action IN ('APPROVED','REJECTED','REVISION_REQUESTED');
CREATE INDEX approval_history ON approval_events(org_id,approval_id,occurred_at DESC,id);

ALTER TABLE audit_events ADD COLUMN approval_id uuid,
    ADD FOREIGN KEY (org_id,approval_id) REFERENCES approval_requests(org_id,id);

-- The migration owner gets temporary read scope to adopt existing draft-ready cases.
CREATE POLICY approval_backfill_runs ON workflow_runs FOR SELECT TO autoflow_owner USING (true);
CREATE POLICY approval_backfill_cases ON enquiries FOR SELECT TO autoflow_owner USING (true);

INSERT INTO approval_requests(org_id,id,enquiry_id,submitted_by,created_at,updated_at)
SELECT DISTINCT ON (r.org_id,r.enquiry_id) r.org_id,r.id,r.enquiry_id,r.created_by,
       coalesce(r.finished_at,r.created_at),coalesce(r.finished_at,r.created_at)
FROM workflow_runs r JOIN enquiries e ON e.org_id=r.org_id AND e.id=r.enquiry_id
WHERE e.status='AWAITING_APPROVAL' AND r.state='SUCCEEDED'
  AND r.result #>> '{validation,outcome}'='AWAITING_APPROVAL'
  AND length(r.result #>> '{response,subject}') BETWEEN 1 AND 180
  AND length(r.result #>> '{response,body}') BETWEEN 1 AND 2500
ORDER BY r.org_id,r.enquiry_id,r.finished_at DESC NULLS LAST,r.id;

INSERT INTO approval_drafts(org_id,approval_id,revision,author_id,recipient,subject,body,created_at)
SELECT a.org_id,a.id,1,a.submitted_by,e.customer_email,r.result #>> '{response,subject}',
       r.result #>> '{response,body}',a.created_at
FROM approval_requests a JOIN workflow_runs r ON r.org_id=a.org_id AND r.id=a.id
JOIN enquiries e ON e.org_id=a.org_id AND e.id=a.enquiry_id;

INSERT INTO approval_events(org_id,approval_id,revision,actor_id,action,occurred_at)
SELECT org_id,id,1,submitted_by,'SUBMITTED',created_at FROM approval_requests;

SET CONSTRAINTS approval_current_draft IMMEDIATE;

DROP POLICY approval_backfill_cases ON enquiries;
DROP POLICY approval_backfill_runs ON workflow_runs;

ALTER TABLE approval_requests ENABLE ROW LEVEL SECURITY;
ALTER TABLE approval_requests FORCE ROW LEVEL SECURITY;
ALTER TABLE approval_drafts ENABLE ROW LEVEL SECURITY;
ALTER TABLE approval_drafts FORCE ROW LEVEL SECURITY;
ALTER TABLE approval_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE approval_events FORCE ROW LEVEL SECURITY;

CREATE POLICY approval_tenant ON approval_requests TO autoflow_app
    USING (org_id=nullif(current_setting('autoflow.org_id',true),'')::uuid)
    WITH CHECK (org_id=nullif(current_setting('autoflow.org_id',true),'')::uuid);
CREATE POLICY approval_draft_tenant ON approval_drafts TO autoflow_app
    USING (org_id=nullif(current_setting('autoflow.org_id',true),'')::uuid)
    WITH CHECK (org_id=nullif(current_setting('autoflow.org_id',true),'')::uuid);
CREATE POLICY approval_event_tenant ON approval_events TO autoflow_app
    USING (org_id=nullif(current_setting('autoflow.org_id',true),'')::uuid)
    WITH CHECK (org_id=nullif(current_setting('autoflow.org_id',true),'')::uuid
        AND actor_id=nullif(current_setting('autoflow.user_id',true),'')::uuid);

GRANT SELECT, INSERT ON approval_requests, approval_drafts, approval_events TO autoflow_app;
GRANT UPDATE (state,revision,version,updated_at,decided_at) ON approval_requests TO autoflow_app;

CREATE FUNCTION approval_actor_label(target uuid)
RETURNS text LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
    SELECT u.email FROM public.users u JOIN public.memberships m ON m.user_id=u.id
    WHERE m.user_id=target AND m.org_id=nullif(current_setting('autoflow.org_id',true),'')::uuid
$$;
REVOKE ALL ON FUNCTION approval_actor_label(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION approval_actor_label(uuid) TO autoflow_app;
