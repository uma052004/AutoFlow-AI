package ai.autoflow.organization;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import ai.autoflow.audit.AuditDetail;
import ai.autoflow.audit.AuditCsv;
import ai.autoflow.audit.AuditWriter;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@Service
public class TenantAccess {
    private static final int EXPORT_BATCH_SIZE = 256;
    private static final String AUDIT_DETAIL_COLUMNS = """
        org_id,id,event_name,occurred_at,actor_id,actor_kind,actor_email,actor_role,
        enquiry_id,workflow_run_id,knowledge_document_id,approval_id,previous_status,
        next_status,correlation_id,approval_revision,settings_resource_type,settings_resource_id
        """;
    private final JdbcTemplate jdbc;
    private final JdbcClient queries;
    private final AuditWriter auditWriter;

    TenantAccess(JdbcTemplate jdbc, AuditWriter auditWriter) {
        this.jdbc = jdbc;
        this.queries = JdbcClient.create(jdbc);
        this.auditWriter = auditWriter;
    }

    public record Membership(UUID userId, UUID organizationId, String slug, String name, String role) {}
    public record AuditEvent(UUID id, String event, String occurredAt) {}
    public record AuditPage(List<AuditEvent> events, String nextCursor) {}
    private record AuditFilters(String action, LocalDate start, LocalDate end, String target, UUID identifier) {}

    public List<Membership> memberships(String email) {
        return jdbc.query("select * from active_memberships(?) order by slug, role", (row, index) ->
            new Membership(row.getObject("user_id", UUID.class), row.getObject("org_id", UUID.class),
                row.getString("slug"), row.getString("name"), row.getString("role")), email);
    }

    @Transactional(readOnly = true)
    public Organization get(String email, UUID orgId) {
        bind(email, orgId);
        return jdbc.query("select id, slug, name from organizations where id = ?", (row, index) ->
            new Organization(row.getObject("id", UUID.class), row.getString("slug"), row.getString("name")),
            orgId).stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional
    public void select(String email, UUID orgId) {
        Membership member = bind(email, orgId);
        auditWriter.record(orgId, AuditWriter.Actor.human(member.userId(), email, null),
            "WORKSPACE_SELECTED", AuditWriter.Context.workspace());
    }

    @Transactional(readOnly = true)
    public AuditPage audit(String email, UUID orgId, String action, LocalDate start, LocalDate end, int limit,
                           String cursor, String search) {
        bind(email, orgId, "AUDITOR");
        if (limit < 1 || limit > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid audit page size.");
        }
        var filters = auditFilters(action, start, end, search);
        var after = cursor == null ? null : AuditCursor.decode(cursor, orgId, action, start, end, filters.target());
        var rows = auditQuery("id,event_name,occurred_at", orgId, filters, after, limit + 1)
            .query((row, index) -> new AuditEvent(row.getObject("id", UUID.class),
                row.getString("event_name"), row.getObject("occurred_at", OffsetDateTime.class).toString())).list();
        if (rows.size() <= limit) return new AuditPage(rows, null);
        var last = rows.get(limit - 1);
        String next = new AuditCursor(OffsetDateTime.parse(last.occurredAt()), last.id())
            .encode(orgId, action, start, end, filters.target());
        return new AuditPage(rows.subList(0, limit), next);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public long exportAudit(String email, UUID orgId, String action, LocalDate start, LocalDate end,
                            String search, Path destination) throws IOException {
        bind(email, orgId, "AUDITOR");
        var filters = auditFilters(action, start, end, search);
        long count = 0;
        AuditCursor after = null;
        try (var output = Files.newBufferedWriter(destination)) {
            AuditCsv.writeHeader(output);
            List<AuditDetail.Stored> batch;
            do {
                batch = auditQuery(AUDIT_DETAIL_COLUMNS, orgId, filters, after, EXPORT_BATCH_SIZE)
                    .query(AuditDetail.Stored.class).list();
                for (var row : batch) AuditCsv.writeEvent(output, row.detail());
                count += batch.size();
                if (batch.size() == EXPORT_BATCH_SIZE) {
                    var last = batch.getLast();
                    after = new AuditCursor(last.occurredAt(), last.id());
                }
            } while (batch.size() == EXPORT_BATCH_SIZE);
        }
        return count;
    }

    private static AuditFilters auditFilters(String action, LocalDate start, LocalDate end, String search) {
        if (!action.matches("[A-Z0-9_]{0,80}")
            || (start != null && (start.getYear() < 1 || start.getYear() > 9999))
            || (end != null && (end.getYear() < 1 || end.getYear() > 9999))
            || (start != null && end != null && end.isBefore(start))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid audit action or date range.");
        }
        String target = search.strip().toUpperCase(Locale.ROOT);
        boolean identifier = target.matches("[0-9A-F]{8}-[0-9A-F]{4}-[0-9A-F]{4}-[0-9A-F]{4}-[0-9A-F]{12}");
        if (!target.isEmpty() && !identifier && !AuditDetail.supportsStatus(target)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Search requires an exact UUID or supported enquiry status.");
        }
        return new AuditFilters(action, start, end, target, identifier ? UUID.fromString(target) : null);
    }

    private JdbcClient.StatementSpec auditQuery(String columns, UUID orgId, AuditFilters filters,
                                                AuditCursor after, int limit) {
        var sql = new StringBuilder("select ").append(columns).append(" from audit_events where org_id=:org");
        if (!filters.action().isEmpty()) sql.append(" and event_name=:action");
        if (filters.start() != null) sql.append(" and occurred_at>=:start");
        if (filters.end() != null) sql.append(" and occurred_at<:end");
        if (filters.identifier() != null) sql.append("""
             and (:target in (id,enquiry_id,workflow_run_id,knowledge_document_id,approval_id,correlation_id,settings_resource_id)
                 or (actor_kind is distinct from 'SYSTEM' and actor_id=:target)
                 or (event_name='WORKSPACE_SELECTED' and org_id=:target))
            """);
        else if (!filters.target().isEmpty()) sql.append(" and (previous_status=:status or next_status=:status)");
        if (after != null) sql.append(" and (occurred_at,id)<(:time,:id)");
        sql.append(" order by occurred_at desc,id desc limit :limit");
        var query = queries.sql(sql.toString()).param("org", orgId).param("limit", limit);
        if (!filters.action().isEmpty()) query.param("action", filters.action());
        if (filters.start() != null) query.param("start", filters.start().atStartOfDay().atOffset(ZoneOffset.UTC));
        if (filters.end() != null) query.param("end", filters.end().plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC));
        if (filters.identifier() != null) query.param("target", filters.identifier());
        else if (!filters.target().isEmpty()) query.param("status", filters.target());
        if (after != null) query.param("time", after.time()).param("id", after.id());
        return query;
    }

    @Transactional(readOnly = true)
    public List<String> auditActions(String email, UUID orgId) {
        bind(email, orgId, "AUDITOR");
        return queries.sql("select distinct event_name from audit_events where org_id=:org order by event_name")
            .param("org", orgId).query(String.class).list();
    }

    @Transactional(readOnly = true)
    public AuditDetail auditDetail(String email, UUID orgId, UUID eventId) {
        bind(email, orgId, "AUDITOR");
        return queries.sql("select " + AUDIT_DETAIL_COLUMNS + " from audit_events where org_id=:org and id=:id")
            .param("org", orgId).param("id", eventId).query(AuditDetail.Stored.class).optional()
            .map(AuditDetail.Stored::detail)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Audit event unavailable."));
    }

    public Membership bind(String email, UUID orgId, String... roles) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Tenant context requires an active transaction.");
        }
        List<Membership> matching = memberships(email).stream()
            .filter(member -> orgId.equals(member.organizationId())).toList();
        if (matching.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        var allowed = List.of(roles);
        Membership member = matching.stream().filter(item -> allowed.isEmpty() || allowed.contains(item.role()))
            .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        jdbc.queryForObject("select set_config('autoflow.org_id', ?, true)", String.class, orgId.toString());
        jdbc.queryForObject("select set_config('autoflow.user_id', ?, true)", String.class, member.userId().toString());
        return member;
    }
}
