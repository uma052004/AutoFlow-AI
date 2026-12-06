CREATE TABLE knowledge_documents (
    org_id uuid REFERENCES organizations(id),
    id uuid DEFAULT gen_random_uuid(),
    actor_id uuid NOT NULL,
    title varchar(180) NOT NULL,
    category text NOT NULL CHECK (category IN ('BILLING','TECHNICAL_SUPPORT','ACCOUNT','FEEDBACK','GENERAL')),
    kind text NOT NULL CHECK (kind IN ('FAQ','POLICY','ARTICLE')),
    format text NOT NULL CHECK (format IN ('pdf','txt','md')),
    source_name varchar(180) NOT NULL,
    source bytea NOT NULL CHECK (octet_length(source) BETWEEN 1 AND 2000000),
    digest varchar(64) NOT NULL,
    status text NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED','PROCESSING','READY','FAILED')),
    revision bigint NOT NULL DEFAULT 1,
    chunk_size int NOT NULL CHECK (chunk_size BETWEEN 200 AND 2000),
    overlap int NOT NULL CHECK (overlap BETWEEN 0 AND 300 AND overlap < chunk_size),
    attempts int NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 3),
    available_at timestamptz NOT NULL DEFAULT now(),
    lease uuid,
    lease_until timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    preview text,
    profile text,
    error_code text,
    PRIMARY KEY (org_id,id),
    UNIQUE (org_id,digest),
    FOREIGN KEY (org_id,actor_id) REFERENCES memberships(org_id,user_id)
);

CREATE TABLE knowledge_chunks (
    org_id uuid NOT NULL,
    id uuid DEFAULT gen_random_uuid(),
    document_id uuid NOT NULL,
    revision bigint NOT NULL,
    ordinal int NOT NULL CHECK (ordinal > 0),
    content text NOT NULL CHECK (length(content) BETWEEN 1 AND 2000),
    embedding vector(384) NOT NULL,
    PRIMARY KEY(org_id,id),
    FOREIGN KEY(org_id,document_id) REFERENCES knowledge_documents(org_id,id) ON DELETE CASCADE,
    UNIQUE(org_id,document_id,revision,ordinal)
);
CREATE INDEX knowledge_queue ON knowledge_documents(available_at)
    WHERE status IN ('QUEUED','PROCESSING');
CREATE INDEX knowledge_listing ON knowledge_documents(org_id,created_at DESC);
ALTER TABLE audit_events ADD COLUMN knowledge_document_id uuid;

ALTER TABLE knowledge_documents ENABLE ROW LEVEL SECURITY;
ALTER TABLE knowledge_documents FORCE ROW LEVEL SECURITY;
ALTER TABLE knowledge_chunks ENABLE ROW LEVEL SECURITY;
ALTER TABLE knowledge_chunks FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_docs ON knowledge_documents TO autoflow_app
    USING (org_id = nullif(current_setting('autoflow.org_id',true),'')::uuid)
    WITH CHECK (org_id = nullif(current_setting('autoflow.org_id',true),'')::uuid);
CREATE POLICY tenant_chunks ON knowledge_chunks TO autoflow_app
    USING (org_id = nullif(current_setting('autoflow.org_id',true),'')::uuid)
    WITH CHECK (org_id = nullif(current_setting('autoflow.org_id',true),'')::uuid);
CREATE POLICY owner_knowledge_claim ON knowledge_documents TO autoflow_owner USING (true) WITH CHECK (true);
GRANT SELECT, INSERT, UPDATE, DELETE ON knowledge_documents, knowledge_chunks TO autoflow_app;

CREATE FUNCTION claim_knowledge_document()
RETURNS TABLE(org_id uuid, document_id uuid, lease uuid, attempt int, exhausted boolean)
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
    WITH candidate AS (
        SELECT d.org_id,d.id,d.attempts FROM public.knowledge_documents d
        WHERE d.status IN ('QUEUED','PROCESSING') AND d.available_at <= now()
          AND (d.lease_until IS NULL OR d.lease_until <= now())
        ORDER BY d.available_at,d.id LIMIT 1 FOR UPDATE SKIP LOCKED
    )
    UPDATE public.knowledge_documents d
    SET status='PROCESSING', lease=gen_random_uuid(), lease_until=now()+interval '70 sec',
        attempts=least(candidate.attempts+1,3), error_code=null
    FROM candidate WHERE d.org_id=candidate.org_id AND d.id=candidate.id
    RETURNING d.org_id,d.id,d.lease,d.attempts,candidate.attempts>=3
$$;
REVOKE ALL ON FUNCTION claim_knowledge_document() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION claim_knowledge_document() TO autoflow_app;
