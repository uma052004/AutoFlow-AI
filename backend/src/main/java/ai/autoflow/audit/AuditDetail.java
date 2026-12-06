package ai.autoflow.audit;

import java.time.OffsetDateTime;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

public record AuditDetail(UUID id, String action, OffsetDateTime timestamp, String resourceType, UUID resourceId,
                          UUID correlationId, Actor actor, Metadata metadata) {
    private static final Set<String> STATUSES = Set.of("PENDING", "PROCESSING", "AWAITING_APPROVAL", "APPROVED", "RESOLVED");
    private static final Set<String> ROLES = Set.of("ORG_ADMIN", "REQUESTER", "OPERATOR", "APPROVER", "AUDITOR");

    public static boolean supportsStatus(String value) {
        return STATUSES.contains(value);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Actor(String kind, UUID memberId, String email, String role,
                        UUID initiatedByMemberId, UUID recordedMemberId) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Metadata(UUID enquiryId, UUID workflowRunId, String previousStatus, String nextStatus,
                           Integer approvalRevision) {}

    public record Stored(UUID orgId, UUID id, String eventName, OffsetDateTime occurredAt, UUID actorId,
                         String actorKind, String actorEmail, String actorRole, UUID enquiryId, UUID workflowRunId,
                         UUID knowledgeDocumentId, UUID approvalId, String previousStatus, String nextStatus,
                         UUID correlationId, Integer approvalRevision, String settingsResourceType, UUID settingsResourceId) {
        public AuditDetail detail() {
            String type;
            UUID resource;
            if (settingsResourceType != null) {
                type = settingsResourceType;
                resource = settingsResourceId;
            } else if (approvalId != null) {
                type = "APPROVAL";
                resource = approvalId;
            } else if (workflowRunId != null) {
                type = "WORKFLOW_RUN";
                resource = workflowRunId;
            } else if (knowledgeDocumentId != null) {
                type = "KNOWLEDGE_DOCUMENT";
                resource = knowledgeDocumentId;
            } else if (enquiryId != null) {
                type = "ENQUIRY";
                resource = enquiryId;
            } else if ("WORKSPACE_SELECTED".equals(eventName)) {
                type = "WORKSPACE";
                resource = orgId;
            } else {
                type = "UNKNOWN";
                resource = null;
            }

            Actor attribution = switch (actorKind == null ? "" : actorKind) {
                case "HUMAN" -> new Actor("HUMAN", actorId, safeEmail(actorEmail), allowed(actorRole, ROLES), null, null);
                case "WORKER" -> new Actor("WORKER", null, null, null, actorId, null);
                case "SYSTEM" -> new Actor("SYSTEM", null, null, null, null, null);
                default -> new Actor("UNKNOWN", null, null, null, null, actorId);
            };
            var safeMetadata = new Metadata(resource != null && resource.equals(enquiryId) ? null : enquiryId,
                resource != null && resource.equals(workflowRunId) ? null : workflowRunId,
                allowed(previousStatus, STATUSES), allowed(nextStatus, STATUSES),
                "APPROVAL".equals(type) ? approvalRevision : null);
            return new AuditDetail(id, eventName, occurredAt, type, resource, correlationId, attribution, safeMetadata);
        }
    }

    private static String allowed(String value, Set<String> values) {
        return value != null && values.contains(value) ? value : null;
    }

    private static String safeEmail(String value) {
        return value != null && value.matches("[^\\s@]+@[^\\s@.]+(?:\\.[^\\s@.]+)+") ? value : null;
    }
}
