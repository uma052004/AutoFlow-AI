package ai.autoflow.identity;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LoginGuardTest {
    @Test
    void limitsAnAddressAndResetsInTheNextWindow() {
        Clock clock = mock(Clock.class);
        when(clock.millis()).thenReturn(Instant.EPOCH.toEpochMilli());
        LoginGuard guard = new LoginGuard(clock);
        for (int attempt = 0; attempt < 12; attempt++) {
            assertTrue(guard.allow("192.0.2.1"));
        }
        assertFalse(guard.allow("192.0.2.1"));
        assertTrue(guard.allow("192.0.2.2"));
        when(clock.millis()).thenReturn(Clock.fixed(Instant.ofEpochSecond(60), ZoneOffset.UTC).millis());
        assertTrue(guard.allow("192.0.2.1"));
    }
}
