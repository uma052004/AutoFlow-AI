package ai.autoflow.analytics;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import ai.autoflow.organization.TenantAccess;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static ai.autoflow.analytics.AnalyticsContracts.*;

@Service
class AnalyticsService {
    private static final List<String> AGENTS = List.of(
        "classification", "extraction", "retrieval", "routing", "response", "validation");
    private final TenantAccess tenants;
    private final JdbcClient db;

    AnalyticsService(TenantAccess tenants, JdbcClient db) {
        this.tenants = tenants;
        this.db = db;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Dashboard dashboard(String email, UUID org, LocalDate start, LocalDate end) {
        tenants.bind(email, org, "OPERATOR", "AUDITOR");
        var range = range(start, end, LocalDate.now(ZoneOffset.UTC));
        return new Dashboard(range, enquiries(org, range), workflow(org, range), agents(org, range), approvals(org, range));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public EnquiryReport enquiryReport(String email, UUID org, LocalDate start, LocalDate end) {
        tenants.bind(email, org, "OPERATOR", "AUDITOR");
        var range = range(start, end, LocalDate.now(ZoneOffset.UTC));
        return new EnquiryReport(range, enquiries(org, range));
    }

    static Range range(LocalDate start, LocalDate end, LocalDate today) {
        LocalDate last = end == null ? today : end;
        if (last.getYear() < 1 || last.getYear() > 9999) throw invalidRange();
        LocalDate first = start == null ? last.minusDays(29) : start;
        if (first.getYear() < 1 || first.getYear() > 9999 || first.isAfter(last)
            || ChronoUnit.DAYS.between(first, last) >= 366) throw invalidRange();
        return new Range(first, last, "UTC");
    }

    private Enquiries enquiries(UUID org, Range range) {
        record Intake(LocalDate day, String status, String category, long total, long synthetic) {}
        var rows = query("""
            select (created_at at time zone 'UTC')::date as day, status, category,
                count(*) as total, count(*) filter (where synthetic) as synthetic
            from enquiries where org_id=:org and created_at>=:from and created_at<:until
            group by 1,2,3
            """, org, range).query(Intake.class).list();
        var byStatus = new LinkedHashMap<String, Long>();
        var byCategory = new LinkedHashMap<String, Long>();
        var days = new LinkedHashMap<LocalDate, Long>();
        long total = 0;
        long synthetic = 0;
        for (var row : rows) {
            total += row.total();
            synthetic += row.synthetic();
            byStatus.merge(row.status(), row.total(), Long::sum);
            byCategory.merge(row.category(), row.total(), Long::sum);
            days.merge(row.day(), row.total(), Long::sum);
        }
        var daily = range.startDate().datesUntil(range.endDate().plusDays(1))
            .map(day -> new Day(day, days.getOrDefault(day, 0L))).toList();
        var resolution = query("""
            with first_resolution as (
                select org_id,enquiry_id,min(occurred_at) as resolved_at
                from audit_events where org_id=:org and event_name='ENQUIRY_STATUS_CHANGED'
                    and next_status='RESOLVED' and previous_status is distinct from 'RESOLVED'
                    and enquiry_id is not null and occurred_at<:until
                group by org_id,enquiry_id
            )
            select avg(extract(epoch from (r.resolved_at-e.created_at))*1000) as average_ms,
                count(*) as sample_count
            from first_resolution r join enquiries e on e.org_id=r.org_id and e.id=r.enquiry_id
            where r.org_id=:org and r.resolved_at>=:from and r.resolved_at>=e.created_at
            """, org, range).query(Average.class).single();
        return new Enquiries(total, synthetic, byStatus, byCategory, daily, resolution);
    }

    private Workflow workflow(UUID org, Range range) {
        var created = counts("""
            select state as label,count(*) as amount from workflow_runs
            where org_id=:org and created_at>=:from and created_at<:until group by state
            """, org, range);
        record Completed(long succeeded, long failed, Double processingMs, long processingCount,
                         Double queueMs, long queueCount) {}
        var completed = query("""
            select count(*) filter (where state='SUCCEEDED') as succeeded,
                count(*) filter (where state='FAILED') as failed,
                avg(extract(epoch from (finished_at-started_at))*1000)
                    filter (where started_at<=finished_at) as processing_ms,
                count(*) filter (where started_at<=finished_at) as processing_count,
                avg(extract(epoch from (started_at-created_at))*1000)
                    filter (where started_at between created_at and finished_at) as queue_ms,
                count(*) filter (where started_at between created_at and finished_at) as queue_count
            from workflow_runs where org_id=:org and finished_at>=:from and finished_at<:until
                and state in ('SUCCEEDED','FAILED')
            """, org, range).query(Completed.class).single();
        return new Workflow(total(created), created, completed.succeeded(), completed.failed(),
            Rate.of(completed.succeeded(), completed.failed()),
            new Average(completed.processingMs(), completed.processingCount()),
            new Average(completed.queueMs(), completed.queueCount()));
    }

    private List<Agent> agents(UUID org, Range range) {
        record Attempts(String agent, long succeeded, long failed, long skipped, long running, Double durationMs) {
            Agent summary() {
                return new Agent(agent, succeeded, failed, skipped, running, Rate.of(succeeded, failed),
                    new Average(durationMs, succeeded));
            }
        }
        var reports = new LinkedHashMap<String, Agent>();
        query("""
            select agent, count(*) filter (where status='SUCCEEDED') as succeeded,
                count(*) filter (where status='FAILED') as failed,
                count(*) filter (where status='SKIPPED') as skipped,
                count(*) filter (where status='RUNNING') as running,
                avg(duration_ms) filter (where status='SUCCEEDED') as duration_ms
            from workflow_steps where org_id=:org and updated_at>=:from and updated_at<:until group by agent
            """, org, range).query(Attempts.class).list()
            .forEach(row -> reports.put(row.agent(), row.summary()));
        return AGENTS.stream().map(name -> reports.getOrDefault(name,
            new Attempts(name, 0, 0, 0, 0, null).summary())).toList();
    }

    private Approvals approvals(UUID org, Range range) {
        var created = counts("""
            select state as label,count(*) as amount from approval_requests
            where org_id=:org and created_at>=:from and created_at<:until group by state
            """, org, range);
        record Decision(String action, long amount, Double durationSumMs, long sampleCount) {}
        var rows = query("""
            select e.action,count(*) as amount,
                sum(extract(epoch from (e.occurred_at-d.created_at))*1000)
                    filter (where e.occurred_at>=d.created_at) as duration_sum_ms,
                count(*) filter (where e.occurred_at>=d.created_at) as sample_count
            from approval_events e join approval_drafts d
                on d.org_id=e.org_id and d.approval_id=e.approval_id and d.revision=e.revision
            where e.org_id=:org and e.occurred_at>=:from and e.occurred_at<:until
                and e.action in ('APPROVED','REJECTED','REVISION_REQUESTED')
            group by e.action
            """, org, range).query(Decision.class).list();
        var decisions = new LinkedHashMap<String, Long>();
        long samples = 0;
        double elapsed = 0;
        for (var row : rows) {
            decisions.put(row.action(), row.amount());
            samples += row.sampleCount();
            if (row.durationSumMs() != null) elapsed += row.durationSumMs();
        }
        return new Approvals(total(created), created, total(decisions), decisions,
            new Average(samples == 0 ? null : elapsed / samples, samples));
    }

    private Map<String, Long> counts(String sql, UUID org, Range range) {
        var counts = new LinkedHashMap<String, Long>();
        query(sql, org, range).query((row, index) -> Map.entry(row.getString("label"), row.getLong("amount")))
            .list().forEach(entry -> counts.put(entry.getKey(), entry.getValue()));
        return counts;
    }

    private JdbcClient.StatementSpec query(String sql, UUID org, Range range) {
        return db.sql(sql).param("org", org)
            .param("from", range.startDate().atStartOfDay().atOffset(ZoneOffset.UTC))
            .param("until", range.endDate().plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC));
    }

    private static long total(Map<String, Long> counts) {
        return counts.values().stream().mapToLong(Long::longValue).sum();
    }

    private static ResponseStatusException invalidRange() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use an inclusive UTC range of one to 366 days.");
    }
}
