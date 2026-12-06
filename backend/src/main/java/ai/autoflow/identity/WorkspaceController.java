package ai.autoflow.identity;

import java.io.IOException;
import java.nio.file.Files;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import java.time.LocalDate;

import ai.autoflow.organization.Organization;
import ai.autoflow.audit.AuditDetail;
import ai.autoflow.organization.TenantAccess;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.format.annotation.DateTimeFormat;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class WorkspaceController {
    private final TenantAccess tenants;

    WorkspaceController(TenantAccess tenants) {
        this.tenants = tenants;
    }

    record Csrf(String token, String headerName) {}
    record Workspace(UserIdentity user, List<TenantAccess.Membership> memberships) {}

    @GetMapping("/auth/csrf")
    Csrf csrf(CsrfToken token) {
        return new Csrf(token.getToken(), token.getHeaderName());
    }

    @GetMapping("/me")
    Workspace me(Principal principal) {
        return new Workspace(new UserIdentity(principal.getName()), tenants.memberships(principal.getName()));
    }

    @GetMapping("/orgs/{orgId}")
    Organization organization(Principal principal, @PathVariable UUID orgId) {
        return tenants.get(principal.getName(), orgId);
    }

    @PostMapping("/orgs/{orgId}/selection")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void select(Principal principal, @PathVariable UUID orgId) {
        tenants.select(principal.getName(), orgId);
    }

    @GetMapping("/orgs/{orgId}/audit-events")
    @Operation(summary = "List tenant audit events", description = "Newest first. Copy X-Next-Cursor into cursor for the next page. Date filters are inclusive UTC calendar days. Search accepts an exact audit identifier (UUID) or a recorded enquiry status.")
    ResponseEntity<List<TenantAccess.AuditEvent>> audit(Principal principal, @PathVariable UUID orgId,
            @RequestParam(defaultValue = "") String action,
            @RequestParam(defaultValue = "") String search,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "100") int limit, @RequestParam(required = false) String cursor) {
        var page = tenants.audit(principal.getName(), orgId, action, startDate, endDate, limit, cursor, search);
        var response = ResponseEntity.ok();
        if (page.nextCursor() != null) response.header("X-Next-Cursor", page.nextCursor());
        return response.body(page.events());
    }

    @GetMapping("/orgs/{orgId}/audit-events/actions")
    @Operation(summary = "List action types present in this workspace's audit events")
    List<String> auditActions(Principal principal, @PathVariable UUID orgId) {
        return tenants.auditActions(principal.getName(), orgId);
    }

    @GetMapping("/orgs/{orgId}/audit-events/export")
    @Operation(summary = "Export matching tenant audit events as CSV",
        description = "Requires AUDITOR. Uses the list's search, action and UTC date filters. Returns 204 when nothing matches.")
    @ApiResponse(responseCode = "200", description = "UTF-8 CSV attachment",
        content = @Content(mediaType = "text/csv", schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "204", description = "No matching audit events")
    @ApiResponse(responseCode = "400", description = "Invalid audit filters")
    @ApiResponse(responseCode = "401", description = "Authentication required")
    @ApiResponse(responseCode = "403", description = "Auditor role required")
    @ApiResponse(responseCode = "404", description = "Workspace unavailable")
    void exportAudit(Principal principal, @PathVariable UUID orgId, HttpServletResponse response,
            @RequestParam(defaultValue = "") String action, @RequestParam(defaultValue = "") String search,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) throws IOException {
        var staged = Files.createTempFile("autoflow-audit-", ".csv");
        try {
            long count = tenants.exportAudit(principal.getName(), orgId, action, startDate, endDate, search, staged);
            response.setHeader("Cache-Control", "no-store");
            if (count == 0) {
                response.setStatus(HttpStatus.NO_CONTENT.value());
                return;
            }
            response.setContentType("text/csv;charset=UTF-8");
            response.setHeader("Content-Disposition", "attachment; filename=\"audit-events.csv\"");
            response.setContentLengthLong(Files.size(staged));
            Files.copy(staged, response.getOutputStream());
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    @GetMapping("/orgs/{orgId}/audit-events/{eventId}")
    @Operation(summary = "Read a redacted audit event", description = "Requires the AUDITOR role in the event's workspace.")
    AuditDetail auditDetail(Principal principal, @PathVariable UUID orgId, @PathVariable UUID eventId) {
        return tenants.auditDetail(principal.getName(), orgId, eventId);
    }
}
