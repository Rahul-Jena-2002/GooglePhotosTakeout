package com.takeoutfix.shared.history;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OperationHistoryDurationTest {

    @Test
    void returnsUnknownWhenDurationIsZeroOrMissing() {
        Instant now = Instant.parse("2026-10-02T12:00:00Z");
        assertEquals("Unknown", OperationHistoryService.formatDuration(null, now));
        assertEquals("Unknown", OperationHistoryService.formatDuration(now, null));
        assertEquals("Unknown", OperationHistoryService.formatDuration(now, now));
        assertEquals("Unknown", OperationHistoryService.formatDuration(Instant.EPOCH, now));
    }

    @Test
    void formatsSubSecondMinutesAndHoursCleanly() {
        Instant start = Instant.parse("2026-10-02T12:00:00Z");
        assertEquals("< 1s", OperationHistoryService.formatDuration(start, start.plusMillis(450)));
        assertEquals("42s", OperationHistoryService.formatDuration(start, start.plusSeconds(42)));
        assertEquals("21m 45s", OperationHistoryService.formatDuration(start, start.plusSeconds(21 * 60 + 45)));
        assertEquals("1h 2m 5s", OperationHistoryService.formatDuration(start, start.plusSeconds(3725)));
    }
}
