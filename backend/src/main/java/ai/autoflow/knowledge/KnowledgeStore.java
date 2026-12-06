package ai.autoflow.knowledge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import ai.autoflow.organization.TenantAccess;
import ai.autoflow.audit.AuditWriter;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@Service
class KnowledgeStore {
    static final Set<String> CATEGORIES = Set.of("BILLING","TECHNICAL_SUPPORT","ACCOUNT","FEEDBACK","GENERAL");
    private static final String[] READ = {"ORG_ADMIN","OPERATOR","APPROVER"};
    private static final String[] WRITE = {"ORG_ADMIN","OPERATOR"};
    private static final String DOCUMENT = """
        select d.id,d.title,d.category,d.kind,d.source_name,d.status,d.created_at,d.profile,d.error_code,
                d.chunk_size,d.overlap,
                (select count(*) from knowledge_chunks c where c.org_id=d.org_id and c.document_id=d.id) as chunk_count
        from knowledge_documents d where d.org_id=:org
        """;
    private final JdbcClient db;
    private final TenantAccess tenants;
    private final AuditWriter auditWriter;

    KnowledgeStore(JdbcClient db, TenantAccess tenants, AuditWriter auditWriter) {
        this.db = db;
        this.tenants = tenants;
        this.auditWriter = auditWriter;
    }

    record Document(UUID id, String title, String category, String kind, String sourceName, String status,
                    OffsetDateTime createdAt, String profile, String errorCode, int chunkSize, int overlap, int chunkCount) {}
    record Preview(Document document, String text) {}
    record Edit(String title, String category, String kind, String text, Integer chunkSize, Integer overlap) {}
    record Hit(UUID documentId, UUID chunkId, String title, String category, int ordinal, String content, double score) {}
    record Lease(UUID org, UUID id, UUID token, int attempt, boolean exhausted) {}
    record Job(String format, byte[] source, int chunkSize, int overlap, long revision, UUID actor) {}

    @Transactional(readOnly = true)
    public void authorize(String email, UUID org) {
        tenants.bind(email, org, READ);
    }

    @Transactional(readOnly = true)
    public List<Document> list(String email, UUID org, String query, String category, String status, String kind) {
        tenants.bind(email, org, READ);
        if (query.length() > 180 || query.indexOf(0) >= 0 ||
            (!category.isEmpty() && !CATEGORIES.contains(category)) ||
            (!status.isEmpty() && !Set.of("QUEUED","PROCESSING","READY","FAILED").contains(status)) ||
            (!kind.isEmpty() && !Set.of("FAQ","POLICY","ARTICLE").contains(kind))) throw bad("Invalid filters.");
        return db.sql(DOCUMENT + """
            and (:q='' or strpos(lower(d.title),lower(:q))>0)
            and (:category='' or d.category=:category) and (:status='' or d.status=:status)
            and (:kind='' or d.kind=:kind) order by d.created_at desc,d.id limit 100
            """).param("org", org).param("q", query.strip()).param("category", category)
            .param("status", status).param("kind", kind).query(this::document).list();
    }

    @Transactional(readOnly = true)
    public Preview detail(String email, UUID org, UUID id) {
        tenants.bind(email, org, READ);
        return preview(org,id);
    }

    @Transactional
    public Preview create(String email, UUID org, Edit edit, String filename, String format, byte[] bytes) {
        var member = tenants.bind(email, org, WRITE);
        var actor = AuditWriter.Actor.human(member.userId(), email, member.role());
        check(edit);
        validateFile(format, bytes);
        String digest = digest(bytes);
        var id = db.sql("""
            insert into knowledge_documents(org_id,actor_id,title,category,kind,source_name,format,source,digest,chunk_size,overlap)
            values(:org,:actor,:title,:category,:kind,:filename,:format,:source,:digest,:size,:overlap)
            on conflict(org_id,digest) do nothing returning id
            """).param("org",org).param("actor",actor.memberId()).param("title",edit.title().strip()).param("category",edit.category())
            .param("kind",edit.kind()).param("filename",filename).param("format",format).param("source",bytes)
            .param("digest",digest).param("size",edit.chunkSize()).param("overlap",edit.overlap()).query(UUID.class).optional();
        if (id.isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT,"This content already exists in the workspace.");
        audit(org,actor,id.get(),"KNOWLEDGE_QUEUED");
        return preview(org,id.get());
    }

    @Transactional
    public Preview edit(String email, UUID org, UUID id, Edit edit) {
        var member = tenants.bind(email, org, WRITE);
        var actor = AuditWriter.Actor.human(member.userId(), email, member.role());
        check(edit);
        requireDocument(org,id);
        byte[] replacement = edit.text() == null ? null : edit.text().getBytes(StandardCharsets.UTF_8);
        if (replacement != null) validateFile("txt", replacement);
        try {
            db.sql("""
                update knowledge_documents set title=:title,category=:category,kind=:kind,
                    source=coalesce(:source,source),digest=coalesce(:digest,digest),actor_id=:actor,
                    format=case when cast(:digest as text) is null then format else 'txt' end,
                    source_name=case when cast(:digest as text) is null then source_name else 'Edited text' end,
                    chunk_size=:size,overlap=:overlap
                where org_id=:org and id=:id
                """).param("org",org).param("id",id).param("actor",actor.memberId()).param("title",edit.title().strip())
                .param("category",edit.category()).param("kind",edit.kind()).param("source",replacement)
                .param("digest",replacement == null ? null : digest(replacement)).param("size",edit.chunkSize())
                .param("overlap",edit.overlap()).update();
        } catch (DuplicateKeyException error) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,"This content already exists in the workspace.");
        }
        reset(org,id,actor);
        return preview(org,id);
    }

    @Transactional
    public Preview reprocess(String email, UUID org, UUID id) {
        var member = tenants.bind(email, org, WRITE);
        var actor = AuditWriter.Actor.human(member.userId(), email, member.role());
        requireDocument(org,id);
        reset(org,id,actor);
        return preview(org,id);
    }

    @Transactional
    public void delete(String email, UUID org, UUID id) {
        var member = tenants.bind(email, org, WRITE);
        var actor = AuditWriter.Actor.human(member.userId(), email, member.role());
        requireDocument(org,id);
        db.sql("delete from knowledge_documents where org_id=:org and id=:id").param("org",org).param("id",id).update();
        audit(org,actor,id,"KNOWLEDGE_DELETED");
    }

    private void reset(UUID org, UUID id, AuditWriter.Actor actor) {
        db.sql("""
            update knowledge_documents set status='QUEUED',revision=revision+1,attempts=0,available_at=now(),
            lease=null,lease_until=null,error_code=null,profile=null,preview=null,actor_id=:actor where org_id=:org and id=:id
            """).param("org",org).param("id",id).param("actor",actor.memberId()).update();
        db.sql("delete from knowledge_chunks where org_id=:org and document_id=:id").param("org",org).param("id",id).update();
        audit(org,actor,id,"KNOWLEDGE_REQUEUED");
    }

    @Transactional
    public java.util.Optional<Lease> claim() {
        return db.sql("select * from claim_knowledge_document()").query((r,i) -> new Lease(
            r.getObject("org_id",UUID.class),r.getObject("document_id",UUID.class),r.getObject("lease",UUID.class),
            r.getInt("attempt"),r.getBoolean("exhausted"))).optional();
    }

    @Transactional(readOnly = true)
    public Job read(Lease lease) {
        scope(lease.org());
        return db.sql("""
            select format,source,chunk_size,overlap,revision,actor_id from knowledge_documents
            where org_id=:org and id=:id and lease=:lease and lease_until>clock_timestamp()
            """).param("org",lease.org()).param("id",lease.id()).param("lease",lease.token()).query((r,i) ->
                new Job(r.getString("format"),r.getBytes("source"),r.getInt("chunk_size"),r.getInt("overlap"),
                    r.getLong("revision"),r.getObject("actor_id",UUID.class))).optional().orElse(null);
    }

    @Transactional
    public void complete(Lease lease, Job job, JsonNode result, String error, boolean retryable) {
        UUID org=lease.org(), id=lease.id();
        scope(org);
        boolean valid = db.sql("""
            select id from knowledge_documents where org_id=:org and id=:id and lease=:lease and revision=:revision
                and lease_until>clock_timestamp() for update
            """).param("org",org).param("id",id).param("lease",lease.token()).param("revision",job.revision())
            .query(UUID.class).optional().isPresent();
        if (!valid) return;
        String profile = null, preview = null;
        if (result != null) {
            profile = KnowledgeClient.profile(result);
            preview = result.path("preview").asText();
            var chunks = result.path("chunks");
            if (preview.isBlank() || preview.length()>160000 || !chunks.isArray() || chunks.isEmpty() || chunks.size()>400) {
                throw new KnowledgeClient.Failure("INVALID_KNOWLEDGE_RESPONSE",false);
            }
            int ordinal=0;
            for (var chunk : chunks) {
                String content = chunk.path("content").asText();
                if (content.isBlank() || content.codePointCount(0,content.length())>2000) {
                    throw new KnowledgeClient.Failure("INVALID_KNOWLEDGE_RESPONSE",false);
                }
                db.sql("""
                    insert into knowledge_chunks(org_id,document_id,revision,ordinal,content,embedding)
                    values(:org,:id,:revision,:ordinal,:content,cast(:vector as vector))
                    """).param("org",org).param("id",id).param("revision",job.revision()).param("ordinal",++ordinal)
                    .param("content",content).param("vector",KnowledgeClient.vector(chunk.path("embedding"))).update();
            }
        }
        boolean retry = error != null && retryable && lease.attempt()<3;
        String status = result != null ? "READY" : retry ? "QUEUED" : "FAILED";
        db.sql("""
            update knowledge_documents set status=:status,preview=:preview,profile=:profile,error_code=:error,
                lease=null,lease_until=null,available_at=now()+attempts*interval '2 sec' where org_id=:org and id=:id
            """).param("org",org).param("id",id).param("status",status).param("preview",preview)
            .param("profile",profile).param("error",error).update();
        db.sql("select set_config('autoflow.user_id',:id,true)").param("id",job.actor().toString()).query(String.class).single();
        audit(org,AuditWriter.Actor.worker(job.actor()),id,result!=null ? "KNOWLEDGE_INDEXED" : retry ? "KNOWLEDGE_RETRY_QUEUED" : "KNOWLEDGE_FAILED");
    }

    @Transactional(readOnly = true)
    public boolean hasReady(UUID org) {
        scope(org);
        return db.sql("select exists(select 1 from knowledge_documents where org_id=:org and status='READY')")
            .param("org",org).query(Boolean.class).single();
    }

    @Transactional(readOnly = true)
    public List<Hit> search(UUID org, String text, String profile, String vector, double minimum, int top) {
        scope(org);
        return db.sql("""
            with ranked as (
                select d.id as document_id,c.id as chunk_id,d.title,d.category,c.ordinal,c.content,
                    1-(c.embedding <=> cast(:vector as vector)) as cosine,
                    case when to_tsvector('english',c.content) @@ websearch_to_tsquery('english',:text)
                      then ts_rank(to_tsvector('english',c.content),websearch_to_tsquery('english',:text))
                      else 0 end as lexical
                from knowledge_chunks c join knowledge_documents d on d.org_id=c.org_id and d.id=c.document_id
                where d.org_id=:org and d.status='READY' and d.revision=c.revision and d.profile=:profile
            )
            select document_id,chunk_id,title,category,ordinal,content,
                0.85*cosine+0.15*least(1,lexical*4) as score from ranked
            where cosine>=:minimum or lexical>0
            order by score desc,chunk_id limit :top
            """).param("org",org).param("profile",profile).param("vector",vector).param("text",text)
            .param("minimum",minimum).param("top",top).query(Hit.class).list();
    }

    private void scope(UUID org) {
        db.sql("select set_config('autoflow.org_id',:org,true)").param("org",org.toString()).query(String.class).single();
    }

    private Preview preview(UUID org,UUID id) {
        var item=db.sql(DOCUMENT + " and d.id=:id").param("org",org).param("id",id)
            .query(this::document).optional().orElseThrow(KnowledgeStore::missing);
        var text=db.sql("select preview from knowledge_documents where org_id=:org and id=:id")
            .param("org",org).param("id",id).query((r,i) -> r.getString("preview")).list();
        return new Preview(item,text.isEmpty()?null:text.getFirst());
    }

    private Document document(ResultSet r,int index) throws SQLException {
        return new Document(r.getObject("id",UUID.class),r.getString("title"),r.getString("category"),r.getString("kind"),
            r.getString("source_name"),r.getString("status"),r.getObject("created_at",OffsetDateTime.class),
            r.getString("profile"),r.getString("error_code"),r.getInt("chunk_size"),r.getInt("overlap"),r.getInt("chunk_count"));
    }

    private void requireDocument(UUID org,UUID id) {
        db.sql("select id from knowledge_documents where org_id=:org and id=:id for update").param("org",org)
            .param("id",id).query(UUID.class).optional().orElseThrow(KnowledgeStore::missing);
    }

    private void audit(UUID org, AuditWriter.Actor actor, UUID id, String name) {
        auditWriter.record(org, actor, name, AuditWriter.Context.knowledge(id));
    }

    static void check(Edit edit) {
        if (edit.title()==null || edit.title().isBlank() || edit.title().strip().length()>180 || edit.title().indexOf(0)>=0
            || edit.category()==null || !CATEGORIES.contains(edit.category()) || edit.kind()==null
            || !Set.of("FAQ","POLICY","ARTICLE").contains(edit.kind()) || edit.chunkSize()==null || edit.overlap()==null
            || edit.chunkSize()<200 || edit.chunkSize()>2000 || edit.overlap()<0 || edit.overlap()>300
            || edit.overlap()>=edit.chunkSize()) throw bad("Invalid document details or chunk settings.");
    }

    static void validateFile(String type,byte[] bytes) {
        if (bytes.length==0 || bytes.length>2_000_000) throw bad("Upload a nonempty document up to 2 MB.");
        if (type.equals("pdf")) {
            if (bytes.length<5 || !new String(bytes,0,5,StandardCharsets.US_ASCII).equals("%PDF-")) {
                throw bad("Invalid PDF signature.");
            }
            return;
        }
        if (!Set.of("txt","md").contains(type)) throw bad("Supported files are PDF, TXT and Markdown.");
        try {
            String text=StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            if (text.replace("\uFEFF","").isBlank() || text.length()>160000 ||
                text.codePoints().anyMatch(c -> c<32 && c!=9 && c!=10 && c!=13)) throw bad("Use a nonempty UTF-8 text document.");
        } catch (java.nio.charset.CharacterCodingException error) {
            throw bad("Use a valid UTF-8 text document.");
        }
    }

    private static String digest(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    static ResponseStatusException bad(String message) { return new ResponseStatusException(HttpStatus.BAD_REQUEST,message); }
    private static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND,"Document unavailable."); }
}
