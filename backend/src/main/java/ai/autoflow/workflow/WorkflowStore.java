package ai.autoflow.workflow;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import ai.autoflow.organization.TenantAccess;
import ai.autoflow.audit.AuditWriter;
import ai.autoflow.approval.ApprovalService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static ai.autoflow.workflow.WorkflowContracts.*;

@Service
class WorkflowStore {
    static final Set<String> AGENTS = Set.of("classification", "extraction", "retrieval", "routing", "response", "validation");
    static final Set<String> CATEGORIES = Set.of("BILLING", "TECHNICAL_SUPPORT", "ACCOUNT", "FEEDBACK", "GENERAL");
    private static final String RUNS = """
        select r.*, e.subject, j.attempts from workflow_runs r
        join enquiries e on e.org_id=r.org_id and e.id=r.enquiry_id
        join workflow_jobs j on j.org_id=r.org_id and j.run_id=r.id where r.org_id=:org
        """;
    private final JdbcClient db;
    private final TenantAccess tenants;
    private final AuditWriter auditWriter;
    private final ApprovalService approvals;
    private final ObjectMapper mapper;

    WorkflowStore(JdbcClient db, TenantAccess tenants, ObjectMapper mapper, ApprovalService approvals, AuditWriter auditWriter) {
        this.db = db;
        this.tenants = tenants;
        this.auditWriter = auditWriter;
        this.mapper = mapper;
        this.approvals = approvals;
    }

    @Transactional
    public Detail start(String email, UUID org, UUID enquiryId, UUID key) {
        var member = tenants.bind(email, org, "OPERATOR");
        UUID actor = member.userId();
        String status = enquiryStatus(org, enquiryId, true);
        var existing = db.sql("""
            select id from workflow_runs where org_id=:org and enquiry_id=:enquiry
            and (request_key=:key or state in ('QUEUED','RUNNING','SUCCEEDED'))
            order by (request_key=:key) desc, created_at desc limit 1
            """).param("org", org).param("enquiry", enquiryId).param("key", key).query(UUID.class).optional();
        if (existing.isPresent()) return load(org, existing.get());
        if ("RESOLVED".equals(status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Reopen this enquiry before processing.");
        UUID id = db.sql("""
            insert into workflow_runs(org_id, enquiry_id, created_by, request_key, state)
            values(:org,:enquiry,:actor,:key,'QUEUED') returning id
            """).param("org", org).param("enquiry", enquiryId).param("actor", actor).param("key", key).query(UUID.class).single();
        db.sql("insert into workflow_jobs(org_id,run_id) values(:org,:run)").param("org", org).param("run", id).update();
        updateEnquiry(org, enquiryId, "PROCESSING", null);
        event(org, AuditWriter.Actor.human(actor, email, member.role()), enquiryId, id, "WORKFLOW_QUEUED", status, "PROCESSING");
        return load(org, id);
    }

    @Transactional(readOnly = true)
    public List<Run> history(String email, UUID org, UUID enquiryId) {
        tenants.bind(email, org, "OPERATOR", "APPROVER");
        if (enquiryId != null) enquiryStatus(org, enquiryId, false);
        String where = enquiryId == null ? "" : " and r.enquiry_id=:enquiry";
        var query = db.sql(RUNS.replace("r.*", "r.id,r.enquiry_id,r.state,r.created_at,r.started_at,r.finished_at,r.error_code,null::jsonb as result")
            + where + " order by r.created_at desc, r.id desc limit 50").param("org", org);
        if (enquiryId != null) query.param("enquiry", enquiryId);
        return query.query(this::run).list();
    }

    @Transactional(readOnly = true)
    public Detail detail(String email, UUID org, UUID id) {
        tenants.bind(email, org, "OPERATOR", "APPROVER");
        return load(org, id);
    }

    private Detail load(UUID org, UUID id) {
        Run run = db.sql(RUNS + " and r.id=:run").param("org", org).param("run", id).query(this::run)
            .optional().orElseThrow(WorkflowStore::missing);
        List<Step> steps = db.sql("""
            select attempt,agent,status,duration_ms,output,error_code from workflow_steps
            where org_id=:org and run_id=:run order by attempt,
            array_position(array['classification','extraction','retrieval','routing','response','validation'], agent)
            """).param("org", org).param("run", id).query((row, index) -> new Step(
                row.getInt("attempt"), row.getString("agent"), row.getString("status"), row.getLong("duration_ms"),
                json(row.getString("output")), row.getString("error_code"))).list();
        return new Detail(run, steps);
    }

    private Run run(ResultSet row, int index) throws SQLException {
        var started = row.getObject("started_at", OffsetDateTime.class);
        var finished = row.getObject("finished_at", OffsetDateTime.class);
        return new Run(row.getObject("id", UUID.class), row.getObject("enquiry_id", UUID.class),
            row.getString("subject"), row.getString("state"), row.getInt("attempts"),
            row.getObject("created_at", OffsetDateTime.class), started, finished,
            started == null || finished == null ? null : Duration.between(started, finished).toMillis(),
            row.getString("error_code"), json(row.getString("result")));
    }

    private JsonNode json(String value) {
        return value == null ? null : mapper.readTree(value);
    }

    @Transactional
    public Optional<Lease> claim() {
        return db.sql("select * from claim_workflow_job()").query((row, index) -> new Lease(
            row.getObject("org_id", UUID.class), row.getObject("run_id", UUID.class), row.getObject("lease", UUID.class),
            row.getInt("attempt"), row.getBoolean("exhausted"))).optional();
    }

    @Transactional
    public Evaluation prepare(Lease lease) {
        scope(lease.organizationId());
        if (!owns(lease)) return null;
        closeRunning(lease, "LEASE_EXPIRED");
        db.sql("""
            update workflow_runs set state='RUNNING', started_at=coalesce(started_at,now()), error_code=null
            where org_id=:org and id=:run
            """).param("org", lease.organizationId()).param("run", lease.runId()).update();
        List<Policy> policies = db.sql("""
            select id,title,category,content from workflow_policies where org_id=:org order by category,id limit 20
            """).param("org", lease.organizationId()).query((row,index) -> new Policy(
                row.getObject("id",UUID.class),row.getString("title"),row.getString("category"),row.getString("content"))).list();
        List<Department> departments = db.sql("""
            select id,name from departments where org_id=:org and active order by name,id limit 30
            """).param("org", lease.organizationId()).query(Department.class).list();
        return db.sql("""
            select e.subject,e.message,e.customer_name,e.customer_email from enquiries e
            join workflow_runs r on r.org_id=e.org_id and r.enquiry_id=e.id where r.org_id=:org and r.id=:run
            """).param("org", lease.organizationId()).param("run", lease.runId()).query((row, index) -> new Evaluation(
                lease.organizationId(), lease.runId(), lease.lease(), lease.attempt(), row.getString("subject"),
                row.getString("message"), row.getString("customer_name"), row.getString("customer_email"), policies, departments)).single();
    }

    @Transactional
    public void progress(Progress progress) {
        if (progress.organizationId() == null || progress.runId() == null || progress.lease() == null
            || progress.attempt() < 1 || progress.attempt() > 3 || progress.agent() == null || !AGENTS.contains(progress.agent())
            || progress.status() == null || !Set.of("RUNNING","SUCCEEDED","FAILED","SKIPPED").contains(progress.status())
            || progress.durationMs() < 0 || progress.durationMs() > 65000
            || (progress.output() != null && !progress.output().isNull()
                && (!progress.output().isObject() || progress.output().toString().length() > 18000))
            || (progress.errorCode() != null && !progress.errorCode().matches("[A-Z_]{1,60}"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid workflow progress.");
        }
        scope(progress.organizationId());
        var lease = new Lease(progress.organizationId(), progress.runId(), progress.lease(), progress.attempt(), false);
        if (!owns(lease)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Workflow lease is no longer active.");
        db.sql("""
            insert into workflow_steps(org_id,run_id,attempt,agent,status,duration_ms,output,error_code)
            values(:org,:run,:attempt,:agent,:status,:duration,cast(:output as jsonb),:error)
            on conflict (org_id,run_id,attempt,agent) do update
            set status=excluded.status,duration_ms=excluded.duration_ms,output=excluded.output,
                error_code=excluded.error_code,updated_at=now()
            where workflow_steps.status='RUNNING'
            """).param("org", progress.organizationId()).param("run", progress.runId()).param("attempt", progress.attempt())
            .param("agent", progress.agent()).param("status", progress.status()).param("duration", progress.durationMs())
            .param("output", progress.output() == null || progress.output().isNull() ? null : progress.output().toString())
            .param("error", progress.errorCode()).update();
    }

    @Transactional
    public void finish(Lease lease, JsonNode result, String error, boolean retryable) {
        UUID org = lease.organizationId();
        scope(org);
        record Target(UUID enquiry, UUID actor) {}
        Target target = db.sql("select enquiry_id,created_by from workflow_runs where org_id=:org and id=:run")
            .param("org", org).param("run", lease.runId()).query((row, index) ->
                new Target(row.getObject("enquiry_id", UUID.class), row.getObject("created_by", UUID.class))).single();
        String previous = enquiryStatus(org, target.enquiry(), true);
        if (!owns(lease)) return;
        db.sql("select set_config('autoflow.user_id',:actor,true)").param("actor", target.actor().toString()).query(String.class).single();
        closeRunning(lease, error == null ? "INCOMPLETE_PROGRESS" : error);
        boolean retry = error != null && retryable && lease.attempt() < 3;
        String state = retry ? "QUEUED" : error == null ? "SUCCEEDED" : "FAILED";
        if (result != null) result = recheckRouting(org, result);
        db.sql("""
            update workflow_runs set state=:state,result=cast(:result as jsonb),error_code=:error,
            finished_at=case when :retry then null else now() end where org_id=:org and id=:run
            """).param("org", org).param("run", lease.runId()).param("state", state)
            .param("result", result == null ? null : result.toString()).param("error", error).param("retry", retry).update();
        db.sql("""
            update workflow_jobs set finished=:finished,lease=null,leased_until=null,
            available_at=now() + attempts * interval '2 seconds' where org_id=:org and run_id=:run
            """).param("org", org).param("run", lease.runId()).param("finished", !retry).update();
        if (retry) {
            event(org, AuditWriter.Actor.worker(target.actor()), target.enquiry(), lease.runId(), "WORKFLOW_RETRY_QUEUED", previous, previous);
            return;
        }
        boolean review = result != null && "AWAITING_APPROVAL".equals(result.path("validation").path("outcome").asText());
        String status = review ? "AWAITING_APPROVAL" : "PENDING";
        String category = result == null ? null : result.path("classification").path("category").asText();
        updateEnquiry(org, target.enquiry(), status, category);
        if (review) approvals.submitWorkflow(org, target.enquiry(), lease.runId(), target.actor(), result.path("response"));
        event(org, AuditWriter.Actor.worker(target.actor()), target.enquiry(), lease.runId(), error != null ? "WORKFLOW_FAILED"
            : review ? "WORKFLOW_AWAITING_APPROVAL" : "WORKFLOW_MANUAL_TRIAGE", previous, status);
    }

    JsonNode recheckRouting(UUID org, JsonNode result) {
        String candidate = result.path("routing").path("departmentId").asText("");
        if (candidate.isEmpty()) return result;
        if (db.sql("select id from departments where org_id=:org and id=:id and active for share")
            .param("org", org).param("id", UUID.fromString(candidate)).query(UUID.class).optional().isPresent()) {
            return result;
        }
        ObjectNode triage = (ObjectNode) result.deepCopy();
        var routing = (ObjectNode) triage.get("routing");
        routing.putNull("departmentId");
        routing.putNull("department");
        routing.put("reason", "The recommended department became inactive. Manual routing is required.");
        ((ObjectNode) triage.get("validation")).put("outcome", "MANUAL_TRIAGE");
        triage.putNull("response");
        return triage;
    }

    private void scope(UUID org) {
        db.sql("select set_config('autoflow.org_id',:org,true)").param("org", org.toString()).query(String.class).single();
    }

    private boolean owns(Lease lease) {
        return db.sql("""
            select run_id from workflow_jobs where org_id=:org and run_id=:run and lease=:lease and attempts=:attempt
            and not finished and leased_until > clock_timestamp() for update
            """).param("org", lease.organizationId()).param("run", lease.runId()).param("lease", lease.lease())
            .param("attempt", lease.attempt()).query(UUID.class).optional().isPresent();
    }

    private void closeRunning(Lease lease, String error) {
        db.sql("""
            update workflow_steps set status='FAILED',error_code=:error,updated_at=now()
            where org_id=:org and run_id=:run and status='RUNNING'
            """).param("org", lease.organizationId()).param("run", lease.runId()).param("error", error).update();
    }

    private String enquiryStatus(UUID org, UUID enquiry, boolean lock) {
        return db.sql("select status from enquiries where org_id=:org and id=:id" + (lock ? " for update" : ""))
            .param("org", org).param("id", enquiry).query(String.class).optional().orElseThrow(WorkflowStore::missing);
    }

    private void updateEnquiry(UUID org, UUID id, String status, String category) {
        db.sql("""
            update enquiries set status=:status,category=coalesce(:category,category),updated_at=now(),version=version+1
            where org_id=:org and id=:id
            """).param("org", org).param("id", id).param("status", status).param("category", category).update();
    }

    private void event(UUID org, AuditWriter.Actor actor, UUID enquiry, UUID runId, String event, String previous, String next) {
        auditWriter.record(org, actor, event, AuditWriter.Context.workflow(enquiry, runId, previous, next));
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Enquiry or workflow unavailable.");
    }
}
