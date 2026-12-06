ALTER TABLE organizations ADD COLUMN version bigint NOT NULL DEFAULT 0;
ALTER TABLE memberships ADD COLUMN version bigint NOT NULL DEFAULT 0;
ALTER TABLE departments ADD COLUMN version bigint NOT NULL DEFAULT 0;

CREATE POLICY tenant_org_settings ON organizations FOR UPDATE TO autoflow_app
    USING (id = nullif(current_setting('autoflow.org_id',true),'')::uuid AND active);
CREATE POLICY tenant_members ON memberships TO autoflow_app
    USING (org_id = nullif(current_setting('autoflow.org_id',true),'')::uuid);
CREATE POLICY tenant_member_roles ON membership_roles TO autoflow_app
    USING (org_id = nullif(current_setting('autoflow.org_id',true),'')::uuid);
CREATE POLICY tenant_department_insert ON departments FOR INSERT TO autoflow_app
    WITH CHECK (org_id = nullif(current_setting('autoflow.org_id',true),'')::uuid);
CREATE POLICY tenant_department_update ON departments FOR UPDATE TO autoflow_app
    USING (org_id = nullif(current_setting('autoflow.org_id',true),'')::uuid);
GRANT UPDATE (name,version) ON organizations TO autoflow_app;
GRANT SELECT, INSERT ON memberships TO autoflow_app;
GRANT UPDATE (active,version) ON memberships TO autoflow_app;
GRANT SELECT, INSERT, DELETE ON membership_roles TO autoflow_app;
GRANT INSERT (org_id,id,name), UPDATE (name,active,version) ON departments TO autoflow_app;

CREATE FUNCTION settings_member_identity(workspace uuid, requested_email text)
RETURNS TABLE(user_id uuid, email text)
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
    SELECT u.id,u.email FROM public.users u
    WHERE workspace=nullif(current_setting('autoflow.org_id',true),'')::uuid
      AND EXISTS (SELECT 1 FROM public.memberships m JOIN public.membership_roles r USING(org_id,user_id)
          WHERE m.org_id=workspace AND m.active AND r.role='ORG_ADMIN'
            AND m.user_id=nullif(current_setting('autoflow.user_id',true),'')::uuid)
      AND u.email=requested_email AND u.active AND u.verified_at IS NOT NULL
$$;
CREATE FUNCTION settings_roster_email(workspace uuid, target uuid)
RETURNS text LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
    SELECT u.email FROM public.users u JOIN public.memberships m ON m.user_id=u.id
    WHERE m.org_id=workspace AND u.id=target
      AND workspace=nullif(current_setting('autoflow.org_id',true),'')::uuid
      AND EXISTS (SELECT 1 FROM public.memberships a JOIN public.membership_roles r USING(org_id,user_id)
          WHERE a.org_id=workspace AND a.active AND r.role='ORG_ADMIN'
            AND a.user_id=nullif(current_setting('autoflow.user_id',true),'')::uuid)
$$;
CREATE FUNCTION settings_self(requested_email text)
RETURNS uuid LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$ SELECT id FROM public.users WHERE email=requested_email AND active $$;
REVOKE ALL ON FUNCTION settings_member_identity(uuid,text), settings_roster_email(uuid,uuid), settings_self(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION settings_member_identity(uuid,text), settings_roster_email(uuid,uuid), settings_self(text) TO autoflow_app;
CREATE FUNCTION settings_active_admin_count(workspace uuid)
RETURNS bigint LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
    SELECT count(*) FROM public.memberships m JOIN public.membership_roles r USING(org_id,user_id)
    JOIN public.users u ON u.id=m.user_id
    WHERE m.org_id=workspace AND workspace=nullif(current_setting('autoflow.org_id',true),'')::uuid
      AND m.active AND u.active AND r.role='ORG_ADMIN'
$$;
REVOKE ALL ON FUNCTION settings_active_admin_count(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION settings_active_admin_count(uuid) TO autoflow_app;

CREATE TABLE user_preferences (
    user_id uuid PRIMARY KEY REFERENCES users(id),
    timezone text,
    version bigint NOT NULL CHECK (version > 0)
);
ALTER TABLE user_preferences ENABLE ROW LEVEL SECURITY;
ALTER TABLE user_preferences FORCE ROW LEVEL SECURITY;
CREATE POLICY self_preferences ON user_preferences TO autoflow_app
    USING (user_id = nullif(current_setting('autoflow.user_id',true),'')::uuid);
GRANT SELECT, INSERT ON user_preferences TO autoflow_app;
GRANT UPDATE (timezone,version) ON user_preferences TO autoflow_app;

ALTER TABLE audit_events ADD COLUMN settings_resource_type text,
    ADD COLUMN settings_resource_id uuid,
    ADD CHECK ((settings_resource_type IS NULL) = (settings_resource_id IS NULL)),
    ADD CHECK (settings_resource_type IN ('WORKSPACE','MEMBERSHIP','DEPARTMENT'));
