CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE users (
    id uuid PRIMARY KEY,
    email text NOT NULL UNIQUE CHECK (email = lower(email)),
    password_hash text NOT NULL,
    active boolean NOT NULL DEFAULT true,
    verified_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE organizations (
    id uuid PRIMARY KEY,
    slug text NOT NULL UNIQUE,
    name text NOT NULL,
    active boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE memberships (
    org_id uuid REFERENCES organizations(id),
    user_id uuid REFERENCES users(id),
    active boolean NOT NULL DEFAULT true,
    PRIMARY KEY (org_id, user_id)
);
CREATE TABLE membership_roles (
    org_id uuid NOT NULL,
    user_id uuid NOT NULL,
    role text NOT NULL CHECK (role IN ('ORG_ADMIN','REQUESTER','OPERATOR','APPROVER','AUDITOR')),
    PRIMARY KEY (org_id, user_id, role),
    FOREIGN KEY (org_id, user_id) REFERENCES memberships(org_id, user_id)
);
CREATE TABLE audit_events (
    org_id uuid REFERENCES organizations(id),
    id uuid DEFAULT gen_random_uuid(),
    actor_id uuid NOT NULL,
    event_name text NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (org_id, id),
    FOREIGN KEY (org_id, actor_id) REFERENCES memberships(org_id, user_id)
);
CREATE INDEX audit_timeline ON audit_events(org_id, occurred_at DESC);

ALTER TABLE organizations ENABLE ROW LEVEL SECURITY;
ALTER TABLE organizations FORCE ROW LEVEL SECURITY;
ALTER TABLE memberships ENABLE ROW LEVEL SECURITY;
ALTER TABLE memberships FORCE ROW LEVEL SECURITY;
ALTER TABLE membership_roles ENABLE ROW LEVEL SECURITY;
ALTER TABLE membership_roles FORCE ROW LEVEL SECURITY;
ALTER TABLE audit_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE audit_events FORCE ROW LEVEL SECURITY;

-- The migration owner can seed fixtures and execute narrow identity lookup functions.
CREATE POLICY owner_organizations ON organizations TO autoflow_owner USING (true) WITH CHECK (true);
CREATE POLICY owner_memberships ON memberships TO autoflow_owner USING (true) WITH CHECK (true);
CREATE POLICY owner_membership_roles ON membership_roles TO autoflow_owner USING (true) WITH CHECK (true);
CREATE POLICY tenant_organizations ON organizations TO autoflow_app
    USING (id = nullif(current_setting('autoflow.org_id', true), '')::uuid AND active);
CREATE POLICY tenant_audit ON audit_events TO autoflow_app
    USING (org_id = nullif(current_setting('autoflow.org_id', true), '')::uuid)
    WITH CHECK (org_id = nullif(current_setting('autoflow.org_id', true), '')::uuid
        AND actor_id = nullif(current_setting('autoflow.user_id', true), '')::uuid);

CREATE FUNCTION login_identity(requested_email text)
RETURNS TABLE(email text, password_hash text, active boolean)
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$ SELECT u.email, u.password_hash, u.active FROM public.users u WHERE u.email = requested_email $$;

CREATE FUNCTION active_memberships(requested_email text)
RETURNS TABLE(user_id uuid, org_id uuid, slug text, name text, role text)
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
    SELECT u.id, o.id, o.slug, o.name, r.role
    FROM public.users u
    JOIN public.memberships m ON m.user_id = u.id AND m.active
    JOIN public.organizations o ON o.id = m.org_id AND o.active
    JOIN public.membership_roles r ON r.org_id = o.id AND r.user_id = u.id
    WHERE u.email = requested_email AND u.active
$$;
REVOKE ALL ON FUNCTION login_identity(text), active_memberships(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION login_identity(text), active_memberships(text) TO autoflow_app;
GRANT SELECT ON organizations, audit_events TO autoflow_app;
GRANT INSERT ON audit_events TO autoflow_app;
