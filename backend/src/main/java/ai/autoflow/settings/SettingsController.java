package ai.autoflow.settings;

import java.security.Principal;
import java.util.UUID;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import static ai.autoflow.settings.SettingsService.*;

@RestController
@RequestMapping("/api/v1")
@ApiResponse(responseCode = "400", description = "Invalid request", content = @Content)
@ApiResponse(responseCode = "401", description = "Authentication required", content = @Content)
@ApiResponse(responseCode = "403", description = "Insufficient role or missing CSRF token", content = @Content)
@ApiResponse(responseCode = "404", description = "Requested resource unavailable", content = @Content)
class SettingsController {
    private final SettingsService settings;

    SettingsController(SettingsService settings) { this.settings = settings; }

    @GetMapping("/orgs/{orgId}/settings")
    @Operation(summary = "Read workspace settings as an active member")
    @ApiResponse(responseCode = "200", description = "Workspace profile", useReturnTypeSchema = true)
    Profile profile(Principal actor, @PathVariable UUID orgId) {
        return settings.profile(actor.getName(), orgId);
    }

    @PatchMapping("/orgs/{orgId}")
    @Operation(summary = "Rename a workspace as an administrator")
    @ApiResponse(responseCode = "200", description = "Saved profile", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "Stale workspace version", content = @Content)
    Profile rename(Principal actor, @PathVariable UUID orgId, @RequestBody Rename input) {
        return settings.rename(actor.getName(), orgId, input);
    }

    @GetMapping("/orgs/{orgId}/memberships")
    @Operation(summary = "List workspace memberships as an administrator")
    @ApiResponse(responseCode = "200", description = "Page of workspace memberships", useReturnTypeSchema = true)
    Page<Member> members(Principal actor, @PathVariable UUID orgId,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "30") int size) {
        return settings.members(actor.getName(), orgId, page, size);
    }

    @PostMapping("/orgs/{orgId}/memberships")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Add an eligible existing account by exact email")
    @ApiResponse(responseCode = "201", description = "Created membership", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "Membership already exists", content = @Content)
    Member addMember(Principal actor, @PathVariable UUID orgId, @RequestBody AddMember input) {
        return settings.addMember(actor.getName(), orgId, input);
    }

    @PatchMapping("/orgs/{orgId}/memberships/{userId}")
    @Operation(summary = "Update tenant roles or activation state as an administrator")
    @ApiResponse(responseCode = "200", description = "Saved membership", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "Stale version or last-active-admin conflict", content = @Content)
    Member changeMember(Principal actor, @PathVariable UUID orgId, @PathVariable UUID userId,
                        @RequestBody MemberChange input) {
        return settings.changeMember(actor.getName(), orgId, userId, input);
    }

    @GetMapping("/orgs/{orgId}/settings/departments")
    @Operation(summary = "List active and inactive departments as an administrator")
    @ApiResponse(responseCode = "200", description = "Page of administrative departments", useReturnTypeSchema = true)
    Page<Department> departments(Principal actor, @PathVariable UUID orgId,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "30") int size) {
        return settings.departments(actor.getName(), orgId, page, size);
    }

    @PostMapping("/orgs/{orgId}/departments")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create an active department as an administrator")
    @ApiResponse(responseCode = "201", description = "Created department", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "Department name already exists", content = @Content)
    Department createDepartment(Principal actor, @PathVariable UUID orgId, @RequestBody CreateDepartment input) {
        return settings.createDepartment(actor.getName(), orgId, input);
    }

    @PatchMapping("/orgs/{orgId}/departments/{departmentId}")
    @Operation(summary = "Rename, deactivate or reactivate a department as an administrator")
    @ApiResponse(responseCode = "200", description = "Saved department", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "Stale version or duplicate department name", content = @Content)
    Department changeDepartment(Principal actor, @PathVariable UUID orgId, @PathVariable UUID departmentId,
                                @RequestBody DepartmentChange input) {
        return settings.changeDepartment(actor.getName(), orgId, departmentId, input);
    }

    @GetMapping("/me/preferences")
    @Operation(summary = "Read the authenticated user's timezone preference")
    @ApiResponse(responseCode = "200", description = "Personal preferences", useReturnTypeSchema = true)
    Preferences preferences(Principal actor) { return settings.preferences(actor.getName()); }

    @PatchMapping("/me/preferences")
    @Operation(summary = "Set a personal IANA timezone or null for the device default")
    @ApiResponse(responseCode = "200", description = "Saved personal preferences", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "Stale preference version", content = @Content)
    Preferences changePreferences(Principal actor, @RequestBody PreferenceChange input) {
        return settings.changePreferences(actor.getName(), input);
    }
}
