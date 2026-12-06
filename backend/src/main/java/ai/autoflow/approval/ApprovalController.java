package ai.autoflow.approval;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/orgs/{orgId}/approvals")
@Tag(name = "Approvals", description = "Tenant-scoped review of workflow drafts")
class ApprovalController {
    private final ApprovalService approvals;

    ApprovalController(ApprovalService approvals) {
        this.approvals = approvals;
    }

    @GetMapping
    @Operation(summary = "List reviews by state")
    List<ApprovalService.Summary> list(Principal user, @PathVariable UUID orgId,
                                      @RequestParam(required = false) ApprovalRules.State state) {
        return approvals.list(user.getName(), orgId, state);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Read draft revisions, enquiry evidence and decision history")
    ApprovalService.Detail detail(Principal user, @PathVariable UUID orgId, @PathVariable UUID id) {
        return approvals.detail(user.getName(), orgId, id);
    }

    @PatchMapping("/{id}/draft")
    @Operation(summary = "Create an immutable draft revision and return it to pending review")
    ApprovalService.Detail edit(Principal user, @PathVariable UUID orgId, @PathVariable UUID id,
                                @RequestBody ApprovalService.Edit input) {
        return approvals.edit(user.getName(), orgId, id, input);
    }

    @PostMapping("/{id}/decisions")
    @Operation(summary = "Record a decision for the specified draft revision")
    ApprovalService.Detail decide(Principal user, @PathVariable UUID orgId, @PathVariable UUID id,
                                  @RequestBody ApprovalService.Review input) {
        return approvals.decide(user.getName(), orgId, id, input);
    }
}
