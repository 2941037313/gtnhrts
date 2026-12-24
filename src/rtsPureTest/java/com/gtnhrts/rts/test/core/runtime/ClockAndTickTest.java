package com.gtnhrts.rts.test.core.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.gtnhrts.rts.core.runtime.Clock;
import com.gtnhrts.rts.core.runtime.RuntimeCodes;
import com.gtnhrts.rts.core.runtime.SystemClock;
import com.gtnhrts.rts.core.runtime.TickCounter;
import com.gtnhrts.rts.core.runtime.Ticker;
import org.junit.jupiter.api.Test;

final class ClockAndTickTest {

    @Test
    void tickCounterStartsAtZeroAndAdvancesByOne() {
        TickCounter counter = new TickCounter();
        Ticker ticker = counter;
        assertEquals(0L, ticker.tick());
        assertEquals(1L, counter.advance());
        assertEquals(2L, counter.advance());
        assertEquals(2L, ticker.tick());
    }

    @Test
    void tickCounterCanResumeFromPersistedTick() {
        TickCounter counter = new TickCounter(41L);
        assertEquals(41L, counter.tick());
        assertEquals(42L, counter.advance());
        assertThrows(IllegalArgumentException.class, () -> new TickCounter(-1L));
    }

    @Test
    void tickCounterFailsAtLongMaxValueWithoutWrapping() {
        TickCounter counter = new TickCounter(Long.MAX_VALUE);
        assertThrows(IllegalStateException.class, counter::advance);
        assertEquals(Long.MAX_VALUE, counter.tick());
    }

    @Test
    void systemClockIsAProductionClockSingleton() {
        assertSame(SystemClock.INSTANCE, SystemClock.INSTANCE);
        Clock clock = SystemClock.INSTANCE;
        assertNotNull(clock);
        assertSame(SystemClock.INSTANCE, clock);
    }

    @Test
    void runtimeCodesAreStable() {
        assertEquals("RTS-RUN-001", RuntimeCodes.MAIN_THREAD_VIOLATION);
        assertEquals("RTS-RUN-002", RuntimeCodes.BUDGET_EXHAUSTED);
        assertEquals("RTS-RUN-003", RuntimeCodes.EXECUTOR_REJECTED);
        assertEquals("RTS-RUN-004", RuntimeCodes.BACKGROUND_FAILURE);
        assertEquals("RTS-RUN-005", RuntimeCodes.STALE_GENERATION);
    }
}
