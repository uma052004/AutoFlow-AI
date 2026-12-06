package ai.autoflow.organization;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

record AuditCursor(OffsetDateTime time, UUID id) {
    static AuditCursor decode(String token, UUID org, String action, LocalDate start, LocalDate end) {
        return decode(token, org, action, start, end, "");
    }

    static AuditCursor decode(String token, UUID org, String action, LocalDate start, LocalDate end, String search) {
        try {
            if (token.length() > 512) throw new IllegalArgumentException();
            String decoded = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
            String prefix = scope(org, action, start, end, search);
            if (!decoded.startsWith(prefix)) throw new IllegalArgumentException();
            String[] parts = decoded.substring(prefix.length()).split("\\|", -1);
            if (parts.length != 2) throw new IllegalArgumentException();
            var time = OffsetDateTime.parse(parts[0]);
            if (time.getYear() < 1 || time.getYear() > 9999 || time.getNano() % 1000 != 0) throw new IllegalArgumentException();
            return new AuditCursor(time, UUID.fromString(parts[1]));
        } catch (RuntimeException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid audit cursor for these filters.");
        }
    }

    String encode(UUID org, String action, LocalDate start, LocalDate end) {
        return encode(org, action, start, end, "");
    }

    String encode(UUID org, String action, LocalDate start, LocalDate end, String search) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
            (scope(org, action, start, end, search) + time + "|" + id).getBytes(StandardCharsets.UTF_8));
    }

    private static String scope(UUID org, String action, LocalDate start, LocalDate end, String search) {
        String filters = org + "|" + action + "|" + start + "|" + end + "|";
        return search.isEmpty() ? "1|" + filters : "2|" + filters + search + "|";
    }
}
