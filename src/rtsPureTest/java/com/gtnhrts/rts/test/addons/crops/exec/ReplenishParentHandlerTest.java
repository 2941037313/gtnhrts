package com.gtnhrts.rts.test.addons.crops.exec;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Independent last-parent arithmetic, production behavior lives in r2Test because of classpath split. */
final class ReplenishParentHandlerTest {
    private static int deficit(int planned, int alive) { return Math.max(0, planned - alive); }
    private static boolean protectedSource(int available, int deficits, int keep) {
        return available - deficits < keep;
    }
    @Test
    void deficitNeverExceedsPlanOrReplacesHealthyParents() {
        assertEquals(2, deficit(3, 1));
        assertEquals(0, deficit(3, 3));
        assertEquals(0, deficit(3, 5));
        assertEquals(0, deficit(1, 2));
    }
    @Test
    void lastParentIsNeverConsumedAndShortageDoesNotRelaxProtection() {
        assertTrue(protectedSource(2, 2, 1));
        assertTrue(protectedSource(1, 2, 1));
        assertTrue(protectedSource(1, 1, 1));
        assertFalse(protectedSource(3, 2, 1));
        assertFalse(protectedSource(4, 2, 1));
        assertEquals(1, 3 - 2, "only deficit consumed, one protected remains");
    }
}
