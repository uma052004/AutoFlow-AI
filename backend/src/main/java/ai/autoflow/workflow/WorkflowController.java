package ai.autoflow.workflow;

import java.net.URI;
import java.security.Principal;
import java.util.List;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import static ai.autoflow.workflow.WorkflowContracts.*;

@RestController
@RequestMapping("/api/v1/orgs/{orgId}")
class WorkflowController {
    private final WorkflowStore workflows;

    WorkflowController(WorkflowStore workflows) {
        this.workflows = workflows;
    }

    @PostMapping("/enquiries/{enquiryId}/runs")
    ResponseEntity<Detail> start(Principal user, @PathVariable UUID orgId, @PathVariable UUID enquiryId,
                                 @RequestHeader("Idempotency-Key") UUID key) {
        Detail result = workflows.start(user.getName(), orgId, enquiryId, key);
        return ResponseEntity.accepted().location(URI.create("/api/v1/orgs/" + orgId + "/runs/" + result.run().id())).body(result);
    }

    @GetMapping("/enquiries/{enquiryId}/runs")
    List<Run> history(Principal user, @PathVariable UUID orgId, @PathVariable UUID enquiryId) {
        return workflows.history(user.getName(), orgId, enquiryId);
    }

    @GetMapping("/runs")
    List<Run> list(Principal user, @PathVariable UUID orgId) {
        return workflows.history(user.getName(), orgId, null);
    }

    @GetMapping("/runs/{runId}")
    Detail run(Principal user, @PathVariable UUID orgId, @PathVariable UUID runId) {
        return workflows.detail(user.getName(), orgId, runId);
    }
}
