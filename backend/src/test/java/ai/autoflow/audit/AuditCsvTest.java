package ai.autoflow.audit;

import java.io.StringWriter;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AuditCsvTest {
    @Test
    void escapesDelimitersQuotesAndNewlines() {
        assertEquals("\"a,\"\"b\"\"\r\nc\"", AuditCsv.cell("a,\"b\"\r\nc"));
        assertEquals("\"\"", AuditCsv.cell(null));
    }

    @Test
    void neutralizesFormulaPrefixesIncludingHiddenLeadingCharacters() {
        for (String value : new String[]{"=1+1", "  +1", "-1", "@label", "\ttext", "\rtext",
            "\ntext", "\uFEFF=1", "\u00A0+1", "\uFF1D1", "\u200B@label"}) {
            assertEquals("\"'" + value + "\"", AuditCsv.cell(value), value);
        }
        assertEquals("\"operator@example.test\"", AuditCsv.cell("operator@example.test"));
    }

    @Test
    void writesUtcTimestampAndBlankHistoricalFields() throws Exception {
        var id = UUID.randomUUID();
        var row = new AuditDetail.Stored(UUID.randomUUID(), id, "ENQUIRY_CREATED",
            OffsetDateTime.parse("2026-11-29T12:00:00.123456+05:30"), UUID.randomUUID(),
            null, null, null, null, null, null, null, "PRIVATE_MARKER", null, null, null, null, null);
        var csv = new StringWriter();
        AuditCsv.writeHeader(csv);
        AuditCsv.writeEvent(csv, row.detail());
        assertTrue(csv.toString().endsWith("\"" + id
            + "\",\"ENQUIRY_CREATED\",\"2026-11-29T06:30:00.123456Z\",\"UNKNOWN\",\"\",\"\",\"UNKNOWN\",\"\",\"\"\r\n"));
        assertFalse(csv.toString().contains("PRIVATE_MARKER"));
    }
}
