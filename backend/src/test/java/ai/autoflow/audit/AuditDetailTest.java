package ai.autoflow.audit;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class AuditDetailTest {
    private final UUID org = UUID.randomUUID();
    private final UUID event = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();
    private final UUID enquiry = UUID.randomUUID();
    private final UUID run = UUID.randomUUID();
    private final OffsetDateTime time = OffsetDateTime.parse("2026-11-29T01:02:03Z");

    @Test
    void identifiesApprovalAndUsesOnlyAllowlistedMetadata() {
        var result = new AuditDetail.Stored(org, event, "APPROVAL_APPROVED", time, actor,
            "HUMAN", "reviewer@example.test", "APPROVER", enquiry, run, null, run,
            "sensitive-raw-string", "APPROVED", run, 2, null, null).detail();
        assertEquals(event, result.id());
        assertEquals("APPROVAL", result.resourceType());
        assertEquals(run, result.resourceId());
        assertEquals(run, result.correlationId());
        assertEquals("reviewer@example.test", result.actor().email());
        assertEquals("APPROVER", result.actor().role());
        assertEquals(enquiry, result.metadata().enquiryId());
        assertEquals(2, result.metadata().approvalRevision());
        assertNull(result.metadata().previousStatus());
        var json = JsonMapper.builder().build().valueToTree(result);
        assertFalse(json.path("metadata").has("previousStatus"));
        assertFalse(json.toString().contains("sensitive-raw-string"));
    }

    @Test
    void workerHasAnInitiatorAndSystemHasNoImpliedHuman() {
        var worker = withKind("WORKER");
        assertEquals("WORKER", worker.actor().kind());
        assertEquals(actor, worker.actor().initiatedByMemberId());
        assertNull(worker.actor().memberId());
        assertNull(worker.actor().email());

        var system = withKind("SYSTEM");
        assertEquals("SYSTEM", system.actor().kind());
        assertNull(system.actor().memberId());
        assertNull(system.actor().initiatedByMemberId());
    }

    @Test
    void legacyMemberIsRetainedWithoutInventingAttribution() {
        var result = withKind(null);
        assertEquals("UNKNOWN", result.actor().kind());
        assertEquals(actor, result.actor().recordedMemberId());
        assertNull(result.actor().memberId());
        assertNull(result.actor().email());
        assertNull(result.actor().role());
        assertNull(result.correlationId());
        assertEquals("WORKFLOW_RUN", result.resourceType());
        assertEquals(run, result.resourceId());
    }

    private AuditDetail withKind(String kind) {
        return new AuditDetail.Stored(org, event, "WORKFLOW_FAILED", time, actor, kind, null, null,
            enquiry, run, null, null, "PROCESSING", "PENDING", null, null, null, null).detail();
    }
}
