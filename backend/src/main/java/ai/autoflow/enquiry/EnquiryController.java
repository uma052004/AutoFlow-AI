package ai.autoflow.enquiry;

import java.net.URI;
import java.security.Principal;
import java.util.List;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import static ai.autoflow.enquiry.EnquiryContracts.*;

@RestController
@RequestMapping("/api/v1/orgs/{orgId}")
class EnquiryController {
    private final EnquiryService enquiries;

    EnquiryController(EnquiryService enquiries) {
        this.enquiries = enquiries;
    }

    @GetMapping("/overview")
    Overview overview(Principal principal, @PathVariable UUID orgId) {
        return enquiries.overview(principal.getName(), orgId);
    }

    @GetMapping("/departments")
    List<Department> departments(Principal principal, @PathVariable UUID orgId) {
        return enquiries.departments(principal.getName(), orgId);
    }

    @GetMapping("/enquiries")
    Page list(Principal principal, @PathVariable UUID orgId, @RequestParam(defaultValue = "") String q,
              @RequestParam(required = false) EnquiryStatus status, @RequestParam(required = false) Category category,
              @RequestParam(required = false) Priority priority, @RequestParam(required = false) Source source,
              @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "10") int size) {
        return enquiries.list(principal.getName(), orgId, q, status, category, priority, source, page, size);
    }

    @GetMapping("/enquiries/{id}")
    Detail detail(Principal principal, @PathVariable UUID orgId, @PathVariable UUID id) {
        return enquiries.detail(principal.getName(), orgId, id);
    }

    @PostMapping("/enquiries")
    ResponseEntity<Detail> create(Principal principal, @PathVariable UUID orgId,
                                  @RequestHeader("Idempotency-Key") UUID key, @RequestBody Intake intake) {
        Detail result = enquiries.create(principal.getName(), orgId, key, intake);
        URI location = URI.create("/api/v1/orgs/" + orgId + "/enquiries/" + result.enquiry().id());
        return ResponseEntity.created(location).body(result);
    }

    @PatchMapping("/enquiries/{id}/status")
    Detail update(Principal principal, @PathVariable UUID orgId, @PathVariable UUID id,
                  @RequestBody StatusUpdate update) {
        return enquiries.update(principal.getName(), orgId, id, update);
    }
}
