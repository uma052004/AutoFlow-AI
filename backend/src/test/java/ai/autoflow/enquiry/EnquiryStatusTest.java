package ai.autoflow.enquiry;

import org.junit.jupiter.api.Test;

import static ai.autoflow.enquiry.EnquiryStatus.*;
import static org.junit.jupiter.api.Assertions.*;

class EnquiryStatusTest {
    @Test
    void permitsTriageAndReopening() {
        assertTrue(PENDING.canMoveTo(PROCESSING));
        assertTrue(PROCESSING.canMoveTo(RESOLVED));
        assertTrue(RESOLVED.canMoveTo(PENDING));
    }

    @Test
    void reviewStageCannotBeResolvedDirectly() {
        assertTrue(PROCESSING.canMoveTo(AWAITING_APPROVAL));
        assertTrue(AWAITING_APPROVAL.canMoveTo(PROCESSING));
        assertFalse(PENDING.canMoveTo(AWAITING_APPROVAL));
        assertFalse(AWAITING_APPROVAL.canMoveTo(RESOLVED));
        assertFalse(RESOLVED.canMoveTo(RESOLVED));
    }
}
