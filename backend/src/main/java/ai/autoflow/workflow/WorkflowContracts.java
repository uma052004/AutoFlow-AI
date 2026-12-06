package ai.autoflow.workflow;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

public final class WorkflowContracts {
    private WorkflowContracts() {}

    public record Policy(UUID id, String title, String category, String content, boolean ranked) {
        public Policy(UUID id, String title, String category, String content) {
            this(id,title,category,content,false);
        }
    }
    public record Department(UUID id, String name) {}
    public record Lease(UUID organizationId, UUID runId, UUID lease, int attempt, boolean exhausted) {}
    public record Evaluation(UUID organizationId, UUID runId, UUID lease, int attempt, String subject, String message,
                             String customerName, String customerEmail, List<Policy> policies, List<Department> departments) {}
    public record Progress(UUID organizationId, UUID runId, UUID lease, int attempt, String agent, String status,
                           long durationMs, JsonNode output, String errorCode) {}
    public record Run(UUID id, UUID enquiryId, String subject, String state, int attempts, OffsetDateTime createdAt,
                      OffsetDateTime startedAt, OffsetDateTime finishedAt, Long durationMs, String errorCode, JsonNode result) {}
    public record Step(int attempt, String agent, String status, long durationMs, JsonNode output, String errorCode) {}
    public record Detail(Run run, List<Step> steps) {}
}
