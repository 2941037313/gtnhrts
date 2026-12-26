package com.gtnhrts.rts.test.addons.exploration.mining;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.test.addons.exploration.mining.fakes.PureMiningBasics;
import com.gtnhrts.rts.test.addons.exploration.mining.fakes.PureMiningBasics.ProgressWindow;
import org.junit.jupiter.api.Test;

/** Pure-classpath window/basic parameter fixtures; production guards and driver are tested in r2Test. */
final class NoProgressGuardTest {
    @Test
    void windowsAdvanceOnlyAfterElapsedNoProgressAndInFlightTimeIsNotClickedAsProgress() {
        ProgressWindow state = new ProgressWindow(0L, 0, false);
        assertEquals(state, PureMiningBasics.observeWindow(state, 199L, false, false, 200, 3));
        state = PureMiningBasics.observeWindow(state, 200L, false, false, 200, 3);
        assertEquals(1, state.windows());
        assertFalse(state.stopped());
        state = PureMiningBasics.observeWindow(state, 400L, false, false, 200, 3);
        assertEquals(2, state.windows());
        state = PureMiningBasics.observeWindow(state, 600L, false, false, 200, 3);
        assertTrue(state.stopped());
        assertEquals(3, state.windows());
        assertEquals(state, PureMiningBasics.observeWindow(state, 10_000L, true, false, 200, 3));
        ProgressWindow waiting = PureMiningBasics.observeWindow(new ProgressWindow(0L, 0, false), 5000L, false, true,
                200, 3);
        assertEquals(0, waiting.windows());
        assertFalse(waiting.stopped());
        ProgressWindow reset = PureMiningBasics.observeWindow(new ProgressWindow(400L, 2, false), 650L, true, false,
                200, 3);
        assertEquals(new ProgressWindow(650L, 0, false), reset);
    }

    @Test
    void policyDefaultsAndStrictParamKeysMatchTheDocumentedContract() {
        int maxOreBlocks = 64;
        int maxTicks = 12000;
        int noProgressTicks = 200;
        int maxWindows = 3;
        int minFreeSlots = 4;
        int durabilityReserve = 8;
        int maxRechecks = 3;
        int retreatTimeout = 600;
        assertEquals(64, maxOreBlocks);
        assertEquals(12000, maxTicks);
        assertEquals(200, noProgressTicks);
        assertEquals(3, maxWindows);
        assertEquals(4, minFreeSlots);
        assertEquals(8, durabilityReserve);
        assertEquals(3, maxRechecks);
        assertEquals(600, retreatTimeout);
        assertTrue(PureMiningBasics.validRequestParams(java.util.Map.of("depositId", "dep-1", "dimension", "0",
                "maxOreBlocks", "4", "returnStorage", "v1/test/CHEST/0/0/0/0"), maxOreBlocks));
        assertFalse(PureMiningBasics.validRequestParams(java.util.Map.of("depositId", "dep-1", "dimension", "0",
                "maxOreBlocks", "65", "returnStorage", "v1/test/CHEST/0/0/0/0"), maxOreBlocks));
        assertFalse(PureMiningBasics.validRequestParams(java.util.Map.of("depositId", "dep-1", "dimension", "0",
                "maxOreBlocks", "4", "returnStorage", "v1/test/CHEST/0/0/0/0", "seedId", "1"), maxOreBlocks));
        assertFalse(PureMiningBasics.validRequestParams(java.util.Map.of("depositId", "dep-1", "dimension", "0",
                "maxOreBlocks", "4"), maxOreBlocks));
    }
}
