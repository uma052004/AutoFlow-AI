package ai.autoflow.audit;

import java.io.IOException;
import java.io.Writer;

public final class AuditCsv {
    private AuditCsv() {}

    public static void writeHeader(Writer output) throws IOException {
        output.write("event_id,action,timestamp_utc,actor_type,actor_email,recorded_role,resource_type,resource_id,correlation_id\r\n");
    }

    public static void writeEvent(Writer output, AuditDetail event) throws IOException {
        Object[] fields = {event.id(), event.action(), event.timestamp().toInstant(), event.actor().kind(),
            event.actor().email(), event.actor().role(), event.resourceType(), event.resourceId(), event.correlationId()};
        for (int index = 0; index < fields.length; index++) {
            if (index > 0) output.write(',');
            output.write(cell(fields[index]));
        }
        output.write("\r\n");
    }

    static String cell(Object field) {
        String value = field == null ? "" : field.toString();
        int offset = 0;
        boolean neutralize = false;
        while (offset < value.length()) {
            int character = value.codePointAt(offset);
            if (character == '\t' || character == '\r' || character == '\n') neutralize = true;
            if (!Character.isWhitespace(character) && !Character.isSpaceChar(character)
                && !Character.isISOControl(character) && Character.getType(character) != Character.FORMAT) {
                neutralize |= "=+-@\uFF1D\uFF0B\uFF0D\uFF20".indexOf(character) >= 0;
                break;
            }
            offset += Character.charCount(character);
        }
        return "\"" + (neutralize ? "'" : "") + value.replace("\"", "\"\"") + "\"";
    }
}
