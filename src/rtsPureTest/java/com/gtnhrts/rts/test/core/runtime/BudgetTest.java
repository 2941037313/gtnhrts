package com.gtnhrts.rts.test.core.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.core.runtime.Budget;
import com.gtnhrts.rts.core.runtime.Clock;
import org.junit.jupiter.api.Test;

final class BudgetTest {

    @Test
    void unitBudgetConsumesExactlyAndStaysExhausted() {
        Budget budget = Budget.ofUnits(3L);
        assertFalse(budget.exhausted());
        assertTrue(budget.tryConsume(2L));
        assertEquals(1L, budget.remainingUnits());
        assertFalse(budget.tryConsume(2L));
        assertEquals(1L, budget.remainingUnits());
        assertTrue(budget.tryConsume(0L));
        assertTrue(budget.tryConsume(1L));
        assertTrue(budget.exhausted());
        assertEquals(0L, budget.remainingUnits());
        assertFalse(budget.tryConsume(0L));
        assertFalse(budget.tryConsume(1L));
        assertEquals(Long.MAX_VALUE, budget.remainingMillis());
        assertEquals(0L, budget.elapsedMillis());
    }

    @Test
    void unlimitedBudgetNeverExhausts() {
        Budget budget = Budget.unlimited();
        assertFalse(budget.exhausted());
        assertTrue(budget.tryConsume(0L));
        assertTrue(budget.tryConsume(Long.MAX_VALUE));
        assertFalse(budget.exhausted());
        assertEquals(Long.MAX_VALUE, budget.remainingUnits());
        assertEquals(Long.MAX_VALUE, budget.remainingMillis());
        assertEquals(0L, budget.elapsedMillis());
        assertTrue(budget.tryConsume(0L));
    }

    @Test
    void timeBudgetUsesMonotonicClockAndIgnoresWallClockRollback() {
        ManualClock clock = new ManualClock();
        Budget budget = Budget.ofMillis(100L, clock);
        assertFalse(budget.exhausted());
        assertTrue(budget.tryConsume(1_000_000L));
        assertEquals(Long.MAX_VALUE, budget.remainingUnits());

        clock.advance(40L);
        assertEquals(40L, budget.elapsedMillis());
        assertEquals(60L, budget.remainingMillis());
        assertFalse(budget.exhausted());
        assertTrue(budget.tryConsume(0L));

        clock.backdateWallClock(1_000L);
        assertEquals(40L, budget.elapsedMillis());
        assertEquals(60L, budget.remainingMillis());
        assertFalse(budget.exhausted());
        assertTrue(budget.tryConsume(1L));

        clock.advance(60L);
        assertEquals(100L, budget.elapsedMillis());
        assertTrue(budget.exhausted());
        assertEquals(0L, budget.remainingMillis());
        assertFalse(budget.tryConsume(0L));
        assertFalse(budget.tryConsume(1L));

        clock.advance(100L);
        assertTrue(budget.exhausted());
        assertEquals(0L, budget.remainingMillis());
        assertFalse(budget.tryConsume(0L));
    }

    @Test
    void zeroLimitsAreImmediatelyExhaustedWithoutThrowingOnConsume() {
        ManualClock clock = new ManualClock();
        Budget zeroTime = Budget.of(0L, 10L, clock);
        assertTrue(zeroTime.exhausted());
        assertEquals(0L, zeroTime.remainingMillis());
        assertFalse(zeroTime.tryConsume(0L));
        assertFalse(zeroTime.tryConsume(1L));
        assertEquals(10L, zeroTime.remainingUnits());

        Budget zeroUnits = Budget.ofUnits(0L);
        assertTrue(zeroUnits.exhausted());
        assertEquals(0L, zeroUnits.remainingUnits());
        assertFalse(zeroUnits.tryConsume(0L));

        Budget zeroMillisOnly = Budget.ofMillis(0L, clock);
        assertTrue(zeroMillisOnly.exhausted());
        assertFalse(zeroMillisOnly.tryConsume(0L));
    }

    @Test
    void invalidBudgetArgumentsAreRejectedBeforeAnyStateExists() {
        ManualClock clock = new ManualClock();
        assertThrows(IllegalArgumentException.class, () -> Budget.ofUnits(-1L));
        assertThrows(IllegalArgumentException.class, () -> Budget.ofMillis(-1L, clock));
        assertThrows(IllegalArgumentException.class, () -> Budget.ofMillis(10L, null));
        assertThrows(IllegalArgumentException.class, () -> Budget.of(-1L, 10L, clock));
        assertThrows(IllegalArgumentException.class, () -> Budget.of(10L, -1L, clock));
        assertThrows(IllegalArgumentException.class, () -> Budget.of(10L, 10L, null));
        Budget budget = Budget.ofUnits(10L);
        assertThrows(IllegalArgumentException.class, () -> budget.tryConsume(-1L));
        assertThrows(IllegalArgumentException.class, () -> Budget.unlimited().tryConsume(-1L));
        assertEquals(10L, budget.remainingUnits());
    }

    @Test
    void combinedBudgetRejectsOverspendAndOverflowWithoutPartialConsumption() {
        ManualClock clock = new ManualClock();
        Budget budget = Budget.of(100L, 10L, clock);
        assertTrue(budget.tryConsume(8L));
        assertEquals(2L, budget.remainingUnits());
        assertFalse(budget.tryConsume(3L));
        assertEquals(2L, budget.remainingUnits());
        assertFalse(budget.exhausted());
        assertTrue(budget.tryConsume(2L));
        assertTrue(budget.exhausted());
        assertEquals(0L, budget.remainingUnits());
        assertFalse(budget.tryConsume(0L));

        Budget wide = Budget.of(Long.MAX_VALUE, Long.MAX_VALUE, clock);
        assertTrue(wide.tryConsume(Long.MAX_VALUE));
        assertTrue(wide.exhausted());
        assertEquals(0L, wide.remainingUnits());
        assertFalse(wide.tryConsume(1L));
        assertEquals(0L, wide.remainingUnits());
    }

    private static final class ManualClock implements Clock {
        private static final long NANOS_PER_MILLI = 1_000_000L;
        private long epochMillis = 1_700_000_000_000L;
        private long monotonicNanos = 1_000_000_000L;

        @Override
        public long epochMillis() {
            return epochMillis;
        }

        @Override
        public long monotonicNanos() {
            return monotonicNanos;
        }

        void advance(long millis) {
            if (millis < 0L) {
                throw new IllegalArgumentException("millis must be >= 0");
            }
            epochMillis += millis;
            monotonicNanos += millis * NANOS_PER_MILLI;
        }

        void backdateWallClock(long millis) {
            epochMillis -= millis;
        }
    }
}
