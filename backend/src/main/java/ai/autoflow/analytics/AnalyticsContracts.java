package ai.autoflow.analytics;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

final class AnalyticsContracts {
    record Range(LocalDate startDate, LocalDate endDate, String timezone) {}
    record Average(Double averageMs, long sampleCount) {}
    record Rate(Double fraction, long sampleCount) {
        static Rate of(long succeeded, long failed) {
            long total = succeeded + failed;
            return new Rate(total == 0 ? null : (double) succeeded / total, total);
        }
    }
    record Day(LocalDate date, long count) {}
    record Enquiries(long total, long syntheticCount, Map<String, Long> byStatus, Map<String, Long> byCategory,
                     List<Day> dailyIntake, Average firstResolution) {}
    record EnquiryReport(Range range, Enquiries enquiries) {}
    record Workflow(long created, Map<String, Long> createdByState, long succeeded, long failed,
                    Rate successRate, Average processing, Average initialQueueWait) {}
    record Agent(String agent, long succeeded, long failed, long skipped, long running,
                 Rate successRate, Average successfulDuration) {}
    record Approvals(long created, Map<String, Long> createdByState, long decisions,
                     Map<String, Long> decisionsByAction, Average reviewDuration) {}
    record Dashboard(Range range, Enquiries enquiries, Workflow workflow, List<Agent> agents, Approvals approvals) {}

    private AnalyticsContracts() {}
}
