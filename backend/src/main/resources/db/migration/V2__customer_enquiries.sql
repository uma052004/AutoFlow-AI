CREATE TABLE departments (
    org_id uuid REFERENCES organizations(id),
    id uuid NOT NULL,
    name text NOT NULL,
    active boolean NOT NULL DEFAULT true,
    PRIMARY KEY (org_id, id),
    UNIQUE (org_id, name)
);

CREATE TABLE enquiries (
    org_id uuid REFERENCES organizations(id),
    id uuid DEFAULT gen_random_uuid(),
    created_by uuid NOT NULL,
    customer_name text NOT NULL CHECK (length(customer_name) BETWEEN 1 AND 120),
    customer_email text NOT NULL CHECK (length(customer_email) BETWEEN 3 AND 254),
    subject text NOT NULL CHECK (length(subject) BETWEEN 1 AND 180),
    message text NOT NULL CHECK (length(message) BETWEEN 1 AND 10000),
    source text NOT NULL CHECK (source IN ('EMAIL', 'WEB', 'PHONE', 'CHAT', 'OTHER')),
    category text NOT NULL CHECK (category IN ('GENERAL', 'BILLING', 'TECHNICAL_SUPPORT', 'ACCOUNT', 'FEEDBACK')),
    priority text NOT NULL CHECK (priority IN ('LOW', 'NORMAL', 'HIGH', 'URGENT')),
    department_id uuid,
    status text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'PROCESSING', 'AWAITING_APPROVAL', 'RESOLVED')),
    synthetic boolean NOT NULL DEFAULT false,
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    request_key uuid,
    request_hash text,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (org_id, id),
    FOREIGN KEY (org_id, created_by) REFERENCES memberships(org_id, user_id),
    FOREIGN KEY (org_id, department_id) REFERENCES departments(org_id, id),
    UNIQUE (org_id, created_by, request_key),
    CHECK ((request_key IS NULL) = (request_hash IS NULL))
);

ALTER TABLE audit_events
    ADD COLUMN enquiry_id uuid,
    ADD COLUMN previous_status text,
    ADD COLUMN next_status text,
    ADD FOREIGN KEY (org_id, enquiry_id) REFERENCES enquiries(org_id, id);

CREATE INDEX enquiry_inbox ON enquiries(org_id, created_at DESC, id DESC);
CREATE INDEX enquiry_status ON enquiries(org_id, status);
CREATE INDEX enquiry_audit ON audit_events(org_id, enquiry_id, occurred_at DESC, id DESC);

ALTER TABLE departments ENABLE ROW LEVEL SECURITY;
ALTER TABLE departments FORCE ROW LEVEL SECURITY;
ALTER TABLE enquiries ENABLE ROW LEVEL SECURITY;
ALTER TABLE enquiries FORCE ROW LEVEL SECURITY;

CREATE POLICY owner_departments ON departments TO autoflow_owner USING (true) WITH CHECK (true);
CREATE POLICY owner_enquiries ON enquiries TO autoflow_owner USING (synthetic) WITH CHECK (synthetic);
CREATE POLICY owner_synthetic_audit ON audit_events FOR INSERT TO autoflow_owner
    WITH CHECK (event_name = 'ENQUIRY_CREATED' AND EXISTS (
        SELECT 1 FROM enquiries e WHERE e.org_id = audit_events.org_id AND e.id = audit_events.enquiry_id AND e.synthetic
    ));

CREATE POLICY tenant_departments ON departments FOR SELECT TO autoflow_app
    USING (org_id = nullif(current_setting('autoflow.org_id', true), '')::uuid);
CREATE POLICY tenant_enquiries ON enquiries TO autoflow_app
    USING (org_id = nullif(current_setting('autoflow.org_id', true), '')::uuid)
    WITH CHECK (org_id = nullif(current_setting('autoflow.org_id', true), '')::uuid);
CREATE POLICY enquiry_insert_actor ON enquiries AS RESTRICTIVE FOR INSERT TO autoflow_app
    WITH CHECK (created_by = nullif(current_setting('autoflow.user_id', true), '')::uuid AND NOT synthetic);

GRANT SELECT ON departments, enquiries TO autoflow_app;
GRANT INSERT ON enquiries TO autoflow_app;
GRANT UPDATE (status, updated_at, version) ON enquiries TO autoflow_app;
