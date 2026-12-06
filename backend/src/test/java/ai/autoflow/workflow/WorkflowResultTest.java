package ai.autoflow.workflow;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static ai.autoflow.workflow.WorkflowContracts.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkflowResultTest {
    private final UUID policy = UUID.randomUUID();
    private final UUID department = UUID.randomUUID();
    private final Evaluation input = new Evaluation(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1,
        "Billing", "Duplicate charge", "Demo", "demo@example.test",
        List.of(new Policy(policy, "Tenant refund policy", "BILLING", "Review payment records.")),
        List.of(new Department(department, "Billing")));

    @Test
    void validatesEvidenceAndDepartmentAgainstTheScopedRequest() {
        assertTrue(valid(result(policy, department, policy)));
        assertFalse(valid(result(UUID.randomUUID(), department, policy)));
        assertFalse(valid(result(policy, UUID.randomUUID(), policy)));
        assertFalse(valid(result(policy, department, UUID.randomUUID())));
    }

    @Test
    void requiresReviewDraftAndCompleteInputsForApprovalCheckpoint() {
        String json = result(policy, department, policy);
        assertFalse(valid(json.replace("true", "false")));
        assertFalse(valid(json.replace("\"missing\":[]", "\"missing\":[\"invoice\"]")));
        assertFalse(valid(json.replace("\"body\":\"Billing can investigate.\"", "\"body\":\"\"")));
    }

    private boolean valid(String json) {
        return WorkflowWorker.valid(JsonMapper.builder().build().readTree(json), input);
    }

    private String result(UUID evidenceId, UUID departmentId, UUID citation) {
        return """
            {"provider":"mock","classification":{"category":"BILLING","suspiciousInput":false},
             "extraction":{"missing":[]},"retrieval":{"sources":[{"id":"%s","title":"Tenant refund policy","excerpt":"Review payment records."}]},
             "routing":{"departmentId":"%s","department":"Billing"},
             "response":{"subject":"Duplicate payment","body":"Billing can investigate.","citations":["%s"]},
             "validation":{"outcome":"AWAITING_APPROVAL","requiresHumanApproval":true}}
            """.formatted(evidenceId, departmentId, citation);
    }
}
