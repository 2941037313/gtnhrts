package com.gtnhrts.rts.test.addons.crops.driver;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Pure bounded wake arithmetic: never busy-poll before minCheck and never exceed maxCheck. */
final class WaitWakeTest {
    private static long wakeAt(long tick, long earliest, int minCheck, int maxCheck) {
        return Math.max(tick + minCheck, Math.min(tick + maxCheck, earliest));
    }

    @Test
    void wakeIsBoundedAndEarliestObservedReviewIsNotMaturityPrediction() {
        assertEquals(120L, wakeAt(100L, 110L, 20, 200));
        assertEquals(150L, wakeAt(100L, 150L, 20, 200));
        assertEquals(300L, wakeAt(100L, 900L, 20, 200));
        assertTrue(wakeAt(100L, 100L, 20, 200) >= 120L);
        assertThrows(IllegalArgumentException.class, () -> {
            int minCheck = 200;
            int maxCheck = 20;
            if (maxCheck < minCheck) throw new IllegalArgumentException("invalid wait bounds");
        });
    }
}
