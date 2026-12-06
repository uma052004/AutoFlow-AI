package ai.autoflow.analytics;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class AnalyticsServiceTest {
    private final LocalDate today = LocalDate.of(2026, 11, 30);

    @Test
    void defaultsToThirtyInclusiveUtcDays() {
        var range = AnalyticsService.range(null, null, today);
        assertEquals(today.minusDays(29), range.startDate());
        assertEquals(today, range.endDate());
        assertEquals("UTC", range.timezone());
    }

    @Test
    void allowsLeapYearAndRejectsLongerOrReversedRanges() {
        var first = LocalDate.of(2000, 1, 1);
        var last = LocalDate.of(2000, 12, 31);
        assertEquals(last, AnalyticsService.range(first, last, today).endDate());
        assertThrows(ResponseStatusException.class, () -> AnalyticsService.range(first, last.plusDays(1), today));
        assertThrows(ResponseStatusException.class, () -> AnalyticsService.range(last, first, today));
        assertThrows(ResponseStatusException.class, () -> AnalyticsService.range(null, LocalDate.of(0, 1, 1), today));
    }

    @Test
    void separatesNoTerminalSamplesFromAllFailedSamples() {
        assertNull(AnalyticsContracts.Rate.of(0, 0).fraction());
        assertEquals(0, AnalyticsContracts.Rate.of(0, 0).sampleCount());
        assertEquals(0.0, AnalyticsContracts.Rate.of(0, 3).fraction());
        assertEquals(3, AnalyticsContracts.Rate.of(0, 3).sampleCount());
    }
}
