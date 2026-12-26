package com.gtnhrts.rts.test.addons.crops.exec;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Independent pure durability arithmetic reference. */
final class ToolDurabilityTest {
    private static int remainingAfter(int current, int cost) { return current - cost; }
    private static boolean safe(int current, int cost, int minimum) {
        return current >= 0 && cost > 0 && remainingAfter(current, cost) >= minimum
                && remainingAfter(current, cost) >= 0;
    }
    @Test
    void exactSafeRemainderUsesCurrentMinusCostWithoutAssumingRecovery() {
        assertEquals(8, remainingAfter(10, 2));
        assertTrue(safe(10, 2, 1));
        assertTrue(safe(3, 2, 1));
        assertTrue(safe(2, 2, 0));
        assertFalse(safe(2, 2, 1));
        assertFalse(safe(1, 2, 0));
        assertNotEquals(10, remainingAfter(10, 2), "durability never restores itself");
    }
    @Test
    void unknownZeroCostOrBrokenToolAlwaysFailsClosed() {
        assertFalse(safe(-1, 1, 0));
        assertFalse(safe(10, 0, 0));
        assertFalse(safe(0, 1, 0));
        assertFalse(safe(1, 1, 1));
        assertTrue(safe(2, 1, 1));
        assertFalse(safe(1, 1, 1));
    }
}
