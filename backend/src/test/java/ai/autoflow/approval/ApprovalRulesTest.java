package ai.autoflow.approval;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static ai.autoflow.approval.ApprovalRules.*;
import static org.junit.jupiter.api.Assertions.*;

class ApprovalRulesTest {
    @Test
    void checksDistinctReviewerAndPendingState() {
        UUID operator = UUID.randomUUID();
        UUID reviewer = UUID.randomUUID();
        assertDoesNotThrow(() -> review(State.PENDING, operator, reviewer));
        assertEquals(403, assertThrows(ResponseStatusException.class,
            () -> review(State.PENDING, operator, operator)).getStatusCode().value());
        assertEquals(409, assertThrows(ResponseStatusException.class,
            () -> review(State.APPROVED, operator, reviewer)).getStatusCode().value());
    }

    @Test
    void checksRevisionVersionAndRequiredComments() {
        assertDoesNotThrow(() -> version(4, 3, 4L, 3));
        assertThrows(ResponseStatusException.class, () -> version(4, 3, 4L, 2));
        assertThrows(ResponseStatusException.class, () -> version(4, 3, 3L, 3));
        assertThrows(ResponseStatusException.class, () -> comment(" ", true));
        assertEquals("Review complete", comment(" Review complete ", true));
    }
}
