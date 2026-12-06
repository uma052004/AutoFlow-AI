package ai.autoflow.approval;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import ai.autoflow.organization.TenantAccess;
import ai.autoflow.audit.AuditWriter;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static ai.autoflow.approval.ApprovalRules.*;

@Service
public class ApprovalService {
    private static final String[] READ_ROLES = {"OPERATOR", "APPROVER"};
    private final JdbcClient db;
    private final TenantAccess tenants;
    private final AuditWriter auditWriter;
    private final ObjectMapper mapper;

    ApprovalService(JdbcClient db, TenantAccess tenants, ObjectMapper mapper, AuditWriter auditWriter) {
        this.db = db;
        this.tenants = tenants;
        this.auditWriter = auditWriter;
        this.mapper = mapper;
    }

    public record Summary(UUID id, UUID enquiryId, String subject, String customerName, State state,
                          int revision, OffsetDateTime createdAt, OffsetDateTime updatedAt, OffsetDateTime decidedAt) {}
    public record Draft(int revision, UUID authorId, String author, String recipient, String subject,
                        String body, OffsetDateTime createdAt) {}
    public record Event(UUID id, int revision, String actor, String action, String comment, OffsetDateTime occurredAt) {}
    public record Original(String subject, String message, String customerName, String customerEmail, String status) {}
    public record Detail(UUID id, UUID enquiryId, State state, int revision, long version, OffsetDateTime decidedAt,
                         UUID viewerId, Original enquiry, JsonNode workflow, List<Draft> drafts, List<Event> history) {}
    public record Edit(Long version, Integer revision, String subject, String body, String comment) {}
    public record Review(Long version, Integer revision, Decision decision, String comment) {}
    private record Current(UUID enquiryId, State state, int revision, long version, UUID authorId,
                           String recipient) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public void submitWorkflow(UUID org, UUID enquiry, UUID run, UUID actor, JsonNode draft) {
        db.sql("""
            insert into approval_requests(org_id,id,enquiry_id,submitted_by) values(:org,:id,:enquiry,:actor)
            """).param("org", org).param("id", run).param("enquiry", enquiry).param("actor", actor).update();
        String recipient = db.sql("select customer_email from enquiries where org_id=:org and id=:id")
            .param("org", org).param("id", enquiry).query(String.class).single();
        insertDraft(org, run, 1, actor, recipient, draft.path("subject").asText(), draft.path("body").asText());
        event(org, enquiry, run, 1, AuditWriter.Actor.worker(actor), "SUBMITTED", null, "AWAITING_APPROVAL", "AWAITING_APPROVAL");
    }

    @Transactional(readOnly = true)
    public List<Summary> list(String email, UUID org, State state) {
        tenants.bind(email, org, READ_ROLES);
        var query = db.sql("""
            select a.id,a.enquiry_id,e.subject,e.customer_name,a.state,a.revision,a.created_at,a.updated_at,a.decided_at
            from approval_requests a join enquiries e on e.org_id=a.org_id and e.id=a.enquiry_id
            where a.org_id=:org and (:state='' or a.state=:state)
            order by a.updated_at desc,a.id desc limit 100
            """).param("org", org).param("state", state == null ? "" : state.name());
        return query.query((r, i) -> new Summary(r.getObject("id", UUID.class), r.getObject("enquiry_id", UUID.class),
            r.getString("subject"), r.getString("customer_name"), State.valueOf(r.getString("state")),
            r.getInt("revision"), r.getObject("created_at", OffsetDateTime.class),
            r.getObject("updated_at", OffsetDateTime.class), r.getObject("decided_at", OffsetDateTime.class))).list();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail detail(String email, UUID org, UUID id) {
        UUID actor = tenants.bind(email, org, READ_ROLES).userId();
        return detail(org, id, actor);
    }

    @Transactional
    public Detail decide(String email, UUID org, UUID id, Review input) {
        var member = tenants.bind(email, org, "APPROVER");
        UUID actor = member.userId();
        Current current = lock(org, id);
        ApprovalRules.version(current.version(), current.revision(), input.version(), input.revision());
        review(current.state(), current.authorId(), actor);
        if (input.decision() == null) throw bad("Choose a review decision.");
        String comment = comment(input.comment(), input.decision() != Decision.APPROVE);
        State next = input.decision().state();
        String status = next == State.APPROVED ? "APPROVED" : "PENDING";
        transition(org, current.enquiryId(), "AWAITING_APPROVAL", status);
        db.sql("""
            update approval_requests set state=:state, version=version+1, updated_at=now(), decided_at=now()
            where org_id=:org and id=:id
            """).param("org", org).param("id", id).param("state", next.name()).update();
        event(org, current.enquiryId(), id, current.revision(), AuditWriter.Actor.human(actor, email, member.role()), next.name(), comment, "AWAITING_APPROVAL", status);
        return detail(org, id, actor);
    }

    @Transactional
    public Detail edit(String email, UUID org, UUID id, Edit input) {
        var member = tenants.bind(email, org, "OPERATOR");
        UUID actor = member.userId();
        Current current = lock(org, id);
        ApprovalRules.version(current.version(), current.revision(), input.version(), input.revision());
        if (current.state() != State.PENDING && current.state() != State.REVISION_REQUESTED) throw conflict();
        String subject = text(input.subject(), 180, "Subject");
        String body = text(input.body(), 2500, "Draft");
        String notes = comment(input.comment(), false);
        int revision = current.revision() + 1;
        String previous = current.state() == State.PENDING ? "AWAITING_APPROVAL" : "PENDING";
        transition(org, current.enquiryId(), previous, "AWAITING_APPROVAL");
        insertDraft(org, id, revision, actor, current.recipient(), subject, body);
        db.sql("""
            update approval_requests set state='PENDING', revision=:revision, version=version+1,
                updated_at=now(), decided_at=null where org_id=:org and id=:id
            """).param("org", org).param("id", id).param("revision", revision).update();
        event(org, current.enquiryId(), id, revision, AuditWriter.Actor.human(actor, email, member.role()), "DRAFT_EDITED", notes, previous, "AWAITING_APPROVAL");
        return detail(org, id, actor);
    }

    private Detail detail(UUID org, UUID id, UUID actor) {
        record Snapshot(UUID enquiryId, State state, int revision, long version, OffsetDateTime decidedAt,
                        Original enquiry, JsonNode workflow) {}
        var snapshot = db.sql("""
            select a.enquiry_id,a.state,a.revision,a.version,a.decided_at,
                   e.subject,e.message,e.customer_name,e.customer_email,e.status,r.result
            from approval_requests a join enquiries e on e.org_id=a.org_id and e.id=a.enquiry_id
            join workflow_runs r on r.org_id=a.org_id and r.id=a.id
            where a.org_id=:org and a.id=:id
            """).param("org", org).param("id", id).query((r, i) -> new Snapshot(
                r.getObject("enquiry_id", UUID.class), State.valueOf(r.getString("state")),
                r.getInt("revision"), r.getLong("version"), r.getObject("decided_at", OffsetDateTime.class),
                new Original(r.getString("subject"), r.getString("message"), r.getString("customer_name"),
                    r.getString("customer_email"), r.getString("status")), mapper.readTree(r.getString("result"))))
            .optional().orElseThrow(ApprovalService::missing);
        List<Draft> drafts = db.sql("""
            select revision,author_id,approval_actor_label(author_id) as author,recipient,subject,body,created_at
            from approval_drafts where org_id=:org and approval_id=:id order by revision desc
            """).param("org", org).param("id", id).query(Draft.class).list();
        List<Event> history = db.sql("""
            select id,revision,approval_actor_label(actor_id) as actor,action,comment,occurred_at
            from approval_events where org_id=:org and approval_id=:id order by occurred_at desc,id desc
            """).param("org", org).param("id", id).query(Event.class).list();
        return new Detail(id, snapshot.enquiryId(), snapshot.state(), snapshot.revision(), snapshot.version(),
            snapshot.decidedAt(), actor, snapshot.enquiry(), snapshot.workflow(), drafts, history);
    }

    private Current lock(UUID org, UUID id) {
        UUID enquiry = db.sql("select enquiry_id from approval_requests where org_id=:org and id=:id")
            .param("org", org).param("id", id).query(UUID.class).optional().orElseThrow(ApprovalService::missing);
        db.sql("select id from enquiries where org_id=:org and id=:id for update")
            .param("org", org).param("id", enquiry).query(UUID.class).single();
        return db.sql("""
            select a.enquiry_id,a.state,a.revision,a.version,d.author_id,d.recipient
            from approval_requests a join approval_drafts d
            on d.org_id=a.org_id and d.approval_id=a.id and d.revision=a.revision
            where a.org_id=:org and a.id=:id for update of a
            """).param("org", org).param("id", id).query((r, i) ->
                new Current(r.getObject("enquiry_id", UUID.class), State.valueOf(r.getString("state")),
                    r.getInt("revision"), r.getLong("version"), r.getObject("author_id", UUID.class),
                    r.getString("recipient"))).single();
    }

    private void transition(UUID org, UUID enquiry, String previous, String next) {
        int count = db.sql("""
            update enquiries set status=:next, version=version+1, updated_at=now()
            where org_id=:org and id=:id and status=:previous
            """).param("org", org).param("id", enquiry).param("next", next).param("previous", previous).update();
        if (count != 1) throw conflict();
    }

    private void insertDraft(UUID org, UUID id, int revision, UUID author, String recipient, String subject, String body) {
        db.sql("""
            insert into approval_drafts(org_id,approval_id,revision,author_id,recipient,subject,body)
            values(:org,:id,:revision,:author,:recipient,:subject,:body)
            """).param("org", org).param("id", id).param("revision", revision).param("author", author)
            .param("recipient", recipient).param("subject", subject).param("body", body).update();
    }

    private void event(UUID org, UUID enquiry, UUID id, int revision, AuditWriter.Actor actor, String action, String comment,
                       String previous, String next) {
        db.sql("""
            insert into approval_events(org_id,approval_id,revision,actor_id,action,comment)
            values(:org,:id,:revision,:actor,:action,:comment)
            """).param("org", org).param("id", id).param("revision", revision).param("actor", actor.memberId())
            .param("action", action).param("comment", comment).update();
        auditWriter.record(org, actor, "APPROVAL_" + action,
            AuditWriter.Context.approval(enquiry, id, revision, previous, next));
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Approval unavailable.");
    }
}
