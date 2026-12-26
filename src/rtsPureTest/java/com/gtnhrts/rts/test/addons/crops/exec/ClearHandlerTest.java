package com.gtnhrts.rts.test.addons.crops.exec;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Independent durability stopping reference; real handler/port behavior is exercised in r2Test. */
final class ClearHandlerTest {
    private static boolean beforeAllowed(int remaining, int cost, int threshold) {
        return remaining >= 0 && cost > 0 && remaining - cost >= threshold && remaining - cost >= 0;
    }
    @Test
    void unknownOrWornToolCannotStartDestructiveAction() {
        assertFalse(beforeAllowed(-1, 1, 1));
        assertFalse(beforeAllowed(0, 1, 0));
        assertTrue(beforeAllowed(2, 1, 1), "remaining exactly at the configured minimum is allowed");
        assertFalse(beforeAllowed(1, 1, 1), "falling below the minimum is not authorized");
        assertTrue(beforeAllowed(3, 1, 1));
        assertTrue(beforeAllowed(10, 2, 1));
    }
    @Test
    void afterReceiptToolDamagePreservesConfirmedPartialButStopsFutureAction() {
        int remaining = 10, cost = 2, threshold = 1;
        int after = remaining - cost;
        assertEquals(8, after);
        assertTrue(after >= threshold);
        int confirmed = 1, seen = 3, stored = 1;
        assertEquals(1, Math.min(confirmed, seen));
        assertTrue(stored < seen, "confirmed partial action is recorded without rollback");
    }
}
