package ai.autoflow.analytics;

import java.security.Principal;
import java.time.LocalDate;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import static ai.autoflow.analytics.AnalyticsContracts.*;

@RestController
@RequestMapping("/api/v1/orgs/{orgId}/analytics")
@ApiResponse(responseCode = "400", description = "Invalid date or range")
@ApiResponse(responseCode = "401", description = "Authentication required")
@ApiResponse(responseCode = "403", description = "Operator or auditor role required")
@ApiResponse(responseCode = "404", description = "Workspace unavailable")
class AnalyticsController {
    private final AnalyticsService analytics;

    AnalyticsController(AnalyticsService analytics) {
        this.analytics = analytics;
    }

    @GetMapping("/dashboard")
    @Operation(summary = "Get workspace analytics", description = "Inclusive UTC calendar days, up to 366 days. Returns one consistent snapshot of enquiry intake and resolution, workflows, agent attempts and approvals.")
    @ApiResponse(responseCode = "200", description = "Workspace analytics snapshot", useReturnTypeSchema = true)
    Dashboard dashboard(Principal principal, @PathVariable UUID orgId,
            @RequestParam(required = false) @DateTimeFormat(pattern = "uuuu-MM-dd") LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(pattern = "uuuu-MM-dd") LocalDate endDate) {
        return analytics.dashboard(principal.getName(), orgId, startDate, endDate);
    }

    @GetMapping("/enquiries")
    @Operation(summary = "Get workspace enquiry analytics", description = "Inclusive UTC calendar days, up to 366 days. Returns intake, current status and category breakdowns, and measured first-resolution time.")
    @ApiResponse(responseCode = "200", description = "Workspace enquiry analytics", useReturnTypeSchema = true)
    EnquiryReport enquiries(Principal principal, @PathVariable UUID orgId,
            @RequestParam(required = false) @DateTimeFormat(pattern = "uuuu-MM-dd") LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(pattern = "uuuu-MM-dd") LocalDate endDate) {
        return analytics.enquiryReport(principal.getName(), orgId, startDate, endDate);
    }
}
