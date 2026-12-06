package ai.autoflow.workflow;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkflowDepartmentTest {
    @Test
    void deactivatedCandidateClearsDraftAndRedirectsToTriage() {
        var org = UUID.randomUUID();
        var department = UUID.randomUUID();
        var mapper = JsonMapper.builder().build();
        var result = mapper.readTree("""
            {"routing":{"departmentId":"%s","department":"Billing"},
             "validation":{"outcome":"AWAITING_APPROVAL"},"response":{"subject":"Draft"}}
            """.formatted(department));
        var db = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
        when(db.sql("select id from departments where org_id=:org and id=:id and active for share")
            .param("org", org).param("id", department).query(UUID.class).optional())
            .thenReturn(Optional.empty(), Optional.of(department));
        var store = new WorkflowStore(db, null, mapper, null, null);

        var triage = store.recheckRouting(org, result);
        assertEquals("MANUAL_TRIAGE", triage.path("validation").path("outcome").asText());
        assertTrue(triage.path("routing").path("departmentId").isNull());
        assertTrue(triage.path("response").isNull());
        assertEquals("AWAITING_APPROVAL", result.path("validation").path("outcome").asText());
        assertSame(result, store.recheckRouting(org, result));
    }
}
