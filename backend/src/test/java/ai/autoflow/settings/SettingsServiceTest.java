package ai.autoflow.settings;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class SettingsServiceTest {
    @Test
    void trimsNamesAndRejectsEmptyControlAndOversizedInput() {
        assertEquals("Customer Support", SettingsService.name(" Customer Support "));
        assertThrows(ResponseStatusException.class, () -> SettingsService.name("  "));
        assertThrows(ResponseStatusException.class, () -> SettingsService.name("Line\nBreak"));
        assertThrows(ResponseStatusException.class, () -> SettingsService.name("x".repeat(121)));
    }
}
