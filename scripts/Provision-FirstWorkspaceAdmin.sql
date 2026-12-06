\set ON_ERROR_STOP on
BEGIN;
SELECT set_config('autoflow.bootstrap_workspace', :'workspace', true),
       set_config('autoflow.bootstrap_email', lower(btrim(:'email')), true);

DO $$
DECLARE
    workspace_id uuid;
    member_id uuid;
BEGIN
    SELECT id INTO workspace_id FROM organizations
    WHERE slug=current_setting('autoflow.bootstrap_workspace') AND active FOR UPDATE;
    IF workspace_id IS NULL THEN RAISE EXCEPTION 'Active workspace unavailable'; END IF;

    IF EXISTS (
        SELECT FROM memberships m JOIN membership_roles r USING(org_id,user_id)
        JOIN users u ON u.id=m.user_id
        WHERE m.org_id=workspace_id AND m.active AND u.active AND r.role='ORG_ADMIN'
    ) THEN RAISE EXCEPTION 'An active workspace administrator already exists'; END IF;

    SELECT u.id INTO member_id FROM users u JOIN memberships m ON m.user_id=u.id
    WHERE m.org_id=workspace_id AND m.active AND u.active AND u.verified_at IS NOT NULL
        AND u.email=current_setting('autoflow.bootstrap_email');
    IF member_id IS NULL THEN RAISE EXCEPTION 'Eligible existing member unavailable'; END IF;

    INSERT INTO membership_roles(org_id,user_id,role) VALUES(workspace_id,member_id,'ORG_ADMIN');
    UPDATE memberships SET version=version+1 WHERE org_id=workspace_id AND user_id=member_id;
    INSERT INTO audit_events(org_id,actor_id,event_name,actor_kind,settings_resource_type,settings_resource_id)
    VALUES(workspace_id,member_id,'WORKSPACE_ADMIN_PROVISIONED','SYSTEM','MEMBERSHIP',member_id);
END;
$$;
COMMIT;
