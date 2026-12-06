ALTER TABLE audit_events
    ADD COLUMN actor_kind text CHECK (actor_kind IN ('HUMAN','WORKER','SYSTEM')),
    ADD COLUMN actor_email varchar(254),
    ADD COLUMN actor_role text CHECK (actor_role IN ('ORG_ADMIN','REQUESTER','OPERATOR','APPROVER','AUDITOR')),
    ADD COLUMN correlation_id uuid,
    ADD COLUMN approval_revision integer CHECK (approval_revision > 0),
    ADD CONSTRAINT audit_person_snapshot CHECK (
        (actor_email IS NULL AND actor_role IS NULL) OR actor_kind IS NOT DISTINCT FROM 'HUMAN'
    );
