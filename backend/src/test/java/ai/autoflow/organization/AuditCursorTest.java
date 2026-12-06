package ai.autoflow.organization;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class AuditCursorTest {
    private final UUID org = UUID.randomUUID();
    private final LocalDate date = LocalDate.parse("2026-11-29");
    private final AuditCursor cursor = new AuditCursor(
        OffsetDateTime.parse("2026-11-29T02:03:04.123456Z"), UUID.randomUUID());

    @Test
    void roundTripsTimestampPrecisionAndEventId() {
        String value = cursor.encode(org, "WORKSPACE_SELECTED", date, date);
        assertEquals(cursor, AuditCursor.decode(value, org, "WORKSPACE_SELECTED", date, date));
    }

    @Test
    void rejectsMalformedAndMismatchedScope() {
        String value = cursor.encode(org, "", date, null);
        assertThrows(ResponseStatusException.class, () -> AuditCursor.decode("???", org, "", date, null));
        assertThrows(ResponseStatusException.class, () -> AuditCursor.decode(value, UUID.randomUUID(), "", date, null));
        assertThrows(ResponseStatusException.class, () -> AuditCursor.decode(value, org, "WORKSPACE_SELECTED", date, null));
        assertThrows(ResponseStatusException.class, () -> AuditCursor.decode(value, org, "", date, date));
    }
}
