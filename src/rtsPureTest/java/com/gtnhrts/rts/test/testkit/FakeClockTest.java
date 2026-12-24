package com.gtnhrts.rts.test.testkit;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
final class FakeClockTest {
    @Test void wallRollbackDoesNotMoveMonotonicTime() {
        FakeClock clock = new FakeClock(10_000L);
        assertEquals(10_000L, clock.epochMillis());
        assertEquals(10_000L, clock.millis());
        assertEquals(Instant.ofEpochMilli(10_000L), clock.instant());
        assertEquals(ZoneOffset.UTC, clock.getZone());
        assertSame(clock, clock.withZone(java.time.ZoneId.of("Asia/Shanghai")));
        clock.advanceMillis(500L);
        assertEquals(10_500L, clock.epochMillis());
        assertEquals(500_000_000L, clock.monotonicNanos());
        clock.advanceWallMillis(-1_000L);
        assertEquals(9_500L, clock.epochMillis());
        assertEquals(500_000_000L, clock.monotonicNanos());
        clock.advanceNanos(123L);
        assertEquals(500_000_123L, clock.monotonicNanos());
        clock.setWallMillis(1L);
        assertEquals(1L, clock.millis());
        assertEquals(500_000_123L, clock.monotonicNanos());
    }
}
