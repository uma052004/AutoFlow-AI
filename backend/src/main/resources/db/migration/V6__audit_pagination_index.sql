CREATE INDEX audit_workspace_cursor ON audit_events(org_id, occurred_at DESC, id DESC);
CREATE INDEX audit_workspace_action_cursor ON audit_events(org_id, event_name, occurred_at DESC, id DESC);
