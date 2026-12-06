package ai.autoflow.enquiry;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import ai.autoflow.organization.TenantAccess;
import ai.autoflow.audit.AuditWriter;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static ai.autoflow.enquiry.EnquiryContracts.*;

@Service
class EnquiryService {
    private static final String[] READ_ROLES = {"OPERATOR", "APPROVER"};
    private static final String FROM = """
           from enquiries e left join departments d on d.org_id=e.org_id and d.id=e.department_id
           where e.org_id=:org
           """;
    private static final String FILTERS = """
           and (:q = '' or strpos(lower(e.subject), lower(:q)) > 0
                or strpos(lower(e.customer_name), lower(:q)) > 0 or strpos(lower(e.customer_email), lower(:q)) > 0)
           and (:status = '' or e.status=:status) and (:category = '' or e.category=:category)
           and (:priority = '' or e.priority=:priority) and (:source = '' or e.source=:source)
           """;
    private static final String SELECT = "select e.*, d.name as department ";
    private static final String ORDER = " order by e.created_at desc, e.id desc";
    private final JdbcClient db;
    private final TenantAccess tenants;
    private final AuditWriter auditWriter;

    EnquiryService(JdbcClient db, TenantAccess tenants, AuditWriter auditWriter) {
        this.db = db;
        this.tenants = tenants;
        this.auditWriter = auditWriter;
    }

    @Transactional(readOnly = true)
    public List<Department> departments(String email, UUID org) {
        tenants.bind(email, org, READ_ROLES);
        return db.sql("select id, name from departments where org_id=:org and active order by name")
            .param("org", org).query(Department.class).list();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page list(String email, UUID org, String q, EnquiryStatus status, Category category,
                     Priority priority, Source source, int page, int size) {
        tenants.bind(email, org, READ_ROLES);
        if (page < 1 || page > 100000 || size < 1 || size > 100 || q.length() > 120 || q.indexOf(0) >= 0) {
            throw invalid("Use a search of up to 120 characters, page 1–100000 and size 1–100.");
        }
        long total = filters(db.sql("select count(*) " + FROM + FILTERS), org, q, status, category, priority, source)
            .query(Long.class).single();
        List<Summary> rows = filters(db.sql(SELECT + FROM + FILTERS + ORDER + " limit :limit offset :offset"),
            org, q, status, category, priority, source).param("limit", size).param("offset", (long) (page - 1) * size)
            .query(this::summary).list();
        return new Page(rows, total, page, size);
    }

    private JdbcClient.StatementSpec filters(JdbcClient.StatementSpec query, UUID org, String q,
                                             EnquiryStatus status, Category category, Priority priority, Source source) {
        return query.param("org", org).param("q", q.strip()).param("status", filterValue(status))
            .param("category", filterValue(category)).param("priority", filterValue(priority)).param("source", filterValue(source));
    }

    private String filterValue(Enum<?> value) {
        return value == null ? "" : value.name();
    }

    @Transactional(readOnly = true)
    public Detail detail(String email, UUID org, UUID id) {
        tenants.bind(email, org, READ_ROLES);
        return load(org, id);
    }

    @Transactional
    public Detail create(String email, UUID org, UUID key, Intake input) {
        var actor = tenants.bind(email, org, "OPERATOR");
        Intake intake = input.normalized();
        String hash = fingerprint(intake);
        var existing = replay(org, actor.userId(), key, hash);
        if (existing.isPresent()) return load(org, existing.get());
        if (intake.departmentId() != null && db.sql("""
            select id from departments where org_id=:org and id=:id and active for share
            """).param("org", org).param("id", intake.departmentId()).query(UUID.class).optional().isEmpty()) {
            throw invalid("Choose an active department in this workspace.");
        }
        var inserted = db.sql("""
            insert into enquiries (org_id, created_by, customer_name, customer_email, subject, message, source,
                category, priority, department_id, request_key, request_hash)
            values (:org, :actor, :name, :email, :subject, :message, :source, :category, :priority, :department, :key, :hash)
            on conflict (org_id, created_by, request_key) do nothing returning id
            """).param("org", org).param("actor", actor.userId()).param("name", intake.customerName())
            .param("email", intake.customerEmail()).param("subject", intake.subject()).param("message", intake.message())
            .param("source", intake.source().name()).param("category", intake.category().name())
            .param("priority", intake.priority().name()).param("department", intake.departmentId())
            .param("key", key).param("hash", hash).query(UUID.class).optional();
        if (inserted.isEmpty()) return load(org, replay(org, actor.userId(), key, hash).orElseThrow());
        UUID id = inserted.get();
        event(org, AuditWriter.Actor.human(actor.userId(), email, actor.role()), id, "ENQUIRY_CREATED", null, EnquiryStatus.PENDING);
        return load(org, id);
    }

    private java.util.Optional<UUID> replay(UUID org, UUID actor, UUID key, String hash) {
        return db.sql("""
            select id, request_hash from enquiries where org_id=:org and created_by=:actor and request_key=:key
            """).param("org", org).param("actor", actor).param("key", key).query((row, index) -> {
                if (!hash.equals(row.getString("request_hash"))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "This request key was used for a different enquiry.");
                }
                return row.getObject("id", UUID.class);
            }).optional();
    }

    private String fingerprint(Intake input) {
        var data = List.of(input.customerName(), input.customerEmail(), input.subject(), input.message(),
            input.source().name(), input.category().name(), input.priority().name(),
            input.departmentId() == null ? "" : input.departmentId().toString());
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            for (String value : data) {
                hash.update(value.getBytes(StandardCharsets.UTF_8));
                hash.update((byte) 0);
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    @Transactional
    public Detail update(String email, UUID org, UUID id, StatusUpdate update) {
        var actor = tenants.bind(email, org, "OPERATOR");
        if (update.status() == null || update.version() == null || update.version() < 0) {
            throw invalid("Status and a valid version are required.");
        }
        record Current(EnquiryStatus status, long version) {}
        Current current = db.sql("select status, version from enquiries where org_id=:org and id=:id for update")
            .param("org", org).param("id", id)
            .query((row, index) -> new Current(EnquiryStatus.valueOf(row.getString("status")), row.getLong("version")))
            .optional().orElseThrow(EnquiryService::missing);
        boolean running = db.sql("""
            select exists(select 1 from workflow_runs where org_id=:org and enquiry_id=:id and state in ('QUEUED','RUNNING'))
            """).param("org", org).param("id", id).query(Boolean.class).single();
        if (running) throw new ResponseStatusException(HttpStatus.CONFLICT, "Wait for the active AI workflow to finish.");
        var approval = approval(org, id);
        if (approval != null && approval.blocksManualStatus()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Use the approval workflow to change this status.");
        }
        if (current.version() != update.version() || !current.status().canMoveTo(update.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The enquiry changed or this transition is unavailable. Refresh the enquiry.");
        }
        db.sql("""
            update enquiries set status=:status, updated_at=now(), version=version+1 where org_id=:org and id=:id
            """).param("status", update.status().name()).param("org", org).param("id", id).update();
        event(org, AuditWriter.Actor.human(actor.userId(), email, actor.role()), id, "ENQUIRY_STATUS_CHANGED", current.status(), update.status());
        return load(org, id);
    }

    private void event(UUID org, AuditWriter.Actor actor, UUID id, String event, EnquiryStatus previous, EnquiryStatus next) {
        auditWriter.record(org, actor, event,
            AuditWriter.Context.enquiry(id, previous == null ? null : previous.name(), next.name()));
    }

    private Detail load(UUID org, UUID id) {
        var record = db.sql(SELECT + FROM + " and e.id=:id").param("org", org).param("id", id)
            .query((row, index) -> {
                Summary info = summary(row, index);
                return new Detail(info, row.getString("customer_email"), row.getString("message"),
                    row.getLong("version"), Arrays.stream(EnquiryStatus.values()).filter(info.status()::canMoveTo).toList(),
                    List.of(), null);
            }).optional().orElseThrow(EnquiryService::missing);
        var activity = db.sql("""
            select id, event_name, previous_status, next_status, occurred_at from audit_events
            where org_id=:org and enquiry_id=:id order by occurred_at desc, id desc limit 100
            """).param("org", org).param("id", id).query((row, index) -> new Event(
                row.getObject("id", UUID.class), row.getString("event_name"),
                row.getString("previous_status") == null ? null : EnquiryStatus.valueOf(row.getString("previous_status")),
                EnquiryStatus.valueOf(row.getString("next_status")), row.getObject("occurred_at", OffsetDateTime.class)
            )).list();
        var approval = approval(org, id);
        return new Detail(record.enquiry(), record.customerEmail(), record.message(), record.version(),
            approval != null && approval.blocksManualStatus() ? List.of() : record.allowedStatuses(), activity,
            approval == null ? null : approval.id());
    }

    private record ApprovalLink(UUID id, boolean blocksManualStatus) {}

    private ApprovalLink approval(UUID org, UUID id) {
        return db.sql("""
            select id,state from approval_requests where org_id=:org and enquiry_id=:id
            order by created_at desc,id desc limit 1
            """).param("org", org).param("id", id).query((row, index) ->
                new ApprovalLink(row.getObject("id", UUID.class), !"REJECTED".equals(row.getString("state"))))
            .optional().orElse(null);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Overview overview(String email, UUID org) {
        tenants.bind(email, org, READ_ROLES);
        var statuses = new EnumMap<EnquiryStatus, Long>(EnquiryStatus.class);
        var categories = new EnumMap<Category, Long>(Category.class);
        db.sql("select status, category, count(*) as quantity from enquiries where org_id=:org group by status, category")
            .param("org", org).query((row, index) -> {
                long count = row.getLong("quantity");
                statuses.merge(EnquiryStatus.valueOf(row.getString("status")), count, Long::sum);
                categories.merge(Category.valueOf(row.getString("category")), count, Long::sum);
                return count;
            }).list();
        var activity = db.sql("""
            with days as (
                select ((now() at time zone 'UTC')::date - offset_days) as day
                from generate_series(6, 0, -1) as offsets(offset_days)
            ), counts as (
                select (created_at at time zone 'UTC')::date as day, count(*) as quantity from enquiries
                where org_id=:org and created_at >= ((select min(day) from days)::timestamp at time zone 'UTC')
                group by 1
            )
            select days.day, coalesce(counts.quantity, 0) as quantity
            from days left join counts using (day) order by days.day
            """).param("org", org)
            .query((row, index) -> new Day(row.getObject("day", LocalDate.class), row.getLong("quantity"))).list();
        var recent = db.sql(SELECT + FROM + ORDER + " limit 5").param("org", org).query(this::summary).list();
        return new Overview(statuses.values().stream().mapToLong(Long::longValue).sum(), statuses, categories, activity, recent);
    }

    private Summary summary(ResultSet row, int index) throws SQLException {
        return new Summary(row.getObject("id", UUID.class), row.getString("customer_name"), row.getString("subject"),
            Source.valueOf(row.getString("source")), Category.valueOf(row.getString("category")),
            Priority.valueOf(row.getString("priority")), EnquiryStatus.valueOf(row.getString("status")),
            row.getString("department"), row.getBoolean("synthetic"), row.getObject("created_at", OffsetDateTime.class),
            row.getObject("updated_at", OffsetDateTime.class));
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Enquiry unavailable.");
    }
}
