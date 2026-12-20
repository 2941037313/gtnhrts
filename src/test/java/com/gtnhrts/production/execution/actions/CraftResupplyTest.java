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
    void waitForFinalInventoryGridResultToSettleBeforeDispatchingItsConsumer() {
        assertTrue(waitForInventorySync(true, 5, 1, 1, 1));
        assertTrue(waitForInventorySync(true, 1, 8, 4, 2));
        assertFalse(waitForInventorySync(true, 0, 1, 1, 1));
        assertFalse(waitForInventorySync(true, 0, 0, 1, 1));
        assertTrue(waitForInventorySync(true, 1, 0, 1, 1));
        assertFalse(waitForInventorySync(true, 5, 4, 4, 2));
        assertFalse(waitForInventorySync(false, 5, 1, 1, 1));
    }

    @Test
    void lostWindowOnlyReopensLocallyBeforeAnOutputAttempt() {
        assertTrue(canReopenBeforeResultClick(-1, 0, true));
        assertFalse(canReopenBeforeResultClick(0, 6, true));
        assertFalse(canReopenBeforeResultClick(3, 0, true));
        assertFalse(canReopenBeforeResultClick(-1, 0, false));
    }
}
