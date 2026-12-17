package com.gtnhrts.production.execution.actions;

import org.junit.jupiter.api.Test;

import static com.gtnhrts.production.execution.actions.CraftStationAction.BatchSafetyPolicy.*;
import static org.junit.jupiter.api.Assertions.*;

class CraftResupplyTest {
    @Test
    void canReplaceMortarOrHammerOncePerConfirmedBatch() {
        assertFalse(canFetchReplacement(0, -1));
        assertTrue(canFetchReplacement(12, -1));
        assertFalse(canFetchReplacement(12, 12));
        assertTrue(canFetchReplacement(28, 12));
    }

    @Test
    void lostWindowOnlyReopensLocallyBeforeAnOutputAttempt() {
        assertTrue(canReopenBeforeResultClick(-1, 0, true));
        assertFalse(canReopenBeforeResultClick(0, 6, true));
        assertFalse(canReopenBeforeResultClick(3, 0, true));
        assertFalse(canReopenBeforeResultClick(-1, 0, false));
    }
}
