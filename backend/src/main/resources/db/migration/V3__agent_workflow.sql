CREATE TABLE workflow_policies (
    org_id uuid REFERENCES organizations(id),
    id uuid NOT NULL,
    title varchar(180) NOT NULL,
    category text NOT NULL CHECK (category IN ('BILLING','TECHNICAL_SUPPORT','ACCOUNT','FEEDBACK','GENERAL')),
    content varchar(2500) NOT NULL,
    PRIMARY KEY (org_id, id),
    UNIQUE (org_id, category, title)
);

CREATE TABLE workflow_runs (
    org_id uuid NOT NULL,
    id uuid DEFAULT gen_random_uuid(),
    enquiry_id uuid NOT NULL,
    created_by uuid NOT NULL,
    request_key uuid NOT NULL,
    state text NOT NULL CHECK (state IN ('QUEUED','RUNNING','SUCCEEDED','FAILED')),
    created_at timestamptz NOT NULL DEFAULT now(),
    started_at timestamptz,
    finished_at timestamptz,
    result jsonb,
    error_code text,
    PRIMARY KEY (org_id, id),
    FOREIGN KEY (org_id, enquiry_id) REFERENCES enquiries(org_id, id),
    FOREIGN KEY (org_id, created_by) REFERENCES memberships(org_id, user_id),
    UNIQUE (org_id, enquiry_id, request_key)
);
CREATE UNIQUE INDEX one_active_workflow ON workflow_runs(org_id, enquiry_id)
    WHERE state IN ('QUEUED','RUNNING');
CREATE INDEX workflow_history ON workflow_runs(org_id, enquiry_id, created_at DESC);

CREATE TABLE workflow_jobs (
    org_id uuid NOT NULL,
    run_id uuid NOT NULL,
    attempts int NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 3),
    available_at timestamptz NOT NULL DEFAULT now(),
    lease uuid,
    leased_until timestamptz,
    finished boolean NOT NULL DEFAULT false,
    PRIMARY KEY (org_id, run_id),
    FOREIGN KEY (org_id, run_id) REFERENCES workflow_runs(org_id, id)
);
CREATE INDEX workflow_job_schedule ON workflow_jobs(available_at) WHERE NOT finished;

CREATE TABLE workflow_steps (
    org_id uuid NOT NULL,
    run_id uuid NOT NULL,
    attempt int NOT NULL CHECK (attempt BETWEEN 1 AND 3),
    agent text NOT NULL CHECK (agent IN ('classification','extraction','retrieval','routing','response','validation')),
    status text NOT NULL CHECK (status IN ('RUNNING','SUCCEEDED','FAILED','SKIPPED')),
    duration_ms bigint NOT NULL CHECK (duration_ms >= 0),
    output jsonb,
    error_code text,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (org_id, run_id, attempt, agent),
    FOREIGN KEY (org_id, run_id) REFERENCES workflow_runs(org_id, id)
);
ALTER TABLE audit_events ADD COLUMN workflow_run_id uuid,
    ADD FOREIGN KEY (org_id, workflow_run_id) REFERENCES workflow_runs(org_id, id);

ALTER TABLE workflow_policies ENABLE ROW LEVEL SECURITY;
ALTER TABLE workflow_policies FORCE ROW LEVEL SECURITY;
ALTER TABLE workflow_runs ENABLE ROW LEVEL SECURITY;
ALTER TABLE workflow_runs FORCE ROW LEVEL SECURITY;
ALTER TABLE workflow_jobs ENABLE ROW LEVEL SECURITY;
ALTER TABLE workflow_jobs FORCE ROW LEVEL SECURITY;
ALTER TABLE workflow_steps ENABLE ROW LEVEL SECURITY;
ALTER TABLE workflow_steps FORCE ROW LEVEL SECURITY;

CREATE POLICY owner_policy_seed ON workflow_policies TO autoflow_owner USING (true) WITH CHECK (true);
CREATE POLICY owner_job_claim ON workflow_jobs TO autoflow_owner USING (true) WITH CHECK (true);
CREATE POLICY tenant_policies ON workflow_policies FOR SELECT TO autoflow_app
    USING (org_id = nullif(current_setting('autoflow.org_id',true),'')::uuid);
CREATE POLICY tenant_runs ON workflow_runs TO autoflow_app
    USING (org_id = nullif(current_setting('autoflow.org_id',true),'')::uuid)
    WITH CHECK (org_id = nullif(current_setting('autoflow.org_id',true),'')::uuid);
CREATE POLICY tenant_jobs ON workflow_jobs TO autoflow_app
    USING (org_id = nullif(current_setting('autoflow.org_id',true),'')::uuid)
    WITH CHECK (org_id = nullif(current_setting('autoflow.org_id',true),'')::uuid);
CREATE POLICY tenant_steps ON workflow_steps TO autoflow_app
    USING (org_id = nullif(current_setting('autoflow.org_id',true),'')::uuid)
    WITH CHECK (org_id = nullif(current_setting('autoflow.org_id',true),'')::uuid);

GRANT SELECT ON workflow_policies TO autoflow_app;
GRANT SELECT, INSERT, UPDATE ON workflow_runs, workflow_jobs, workflow_steps TO autoflow_app;
GRANT UPDATE (category) ON enquiries TO autoflow_app;

-- Only queue identifiers and lease metadata cross the transaction's tenant boundary.
CREATE FUNCTION claim_workflow_job()
RETURNS TABLE(org_id uuid, run_id uuid, lease uuid, attempt int, exhausted boolean)
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
    WITH next_job AS (
        SELECT j.org_id, j.run_id, j.attempts
        FROM public.workflow_jobs j
        WHERE NOT j.finished AND j.available_at <= now()
          AND (j.leased_until IS NULL OR j.leased_until <= now())
        ORDER BY j.available_at, j.org_id, j.run_id
        LIMIT 1 FOR UPDATE SKIP LOCKED
    )
    UPDATE public.workflow_jobs j
       SET lease=gen_random_uuid(), leased_until=now() + interval '65 seconds',
           attempts=least(next_job.attempts + 1, 3)
      FROM next_job
     WHERE j.org_id=next_job.org_id AND j.run_id=next_job.run_id
    RETURNING j.org_id, j.run_id, j.lease, j.attempts, next_job.attempts >= 3
$$;
REVOKE ALL ON FUNCTION claim_workflow_job() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION claim_workflow_job() TO autoflow_app;
