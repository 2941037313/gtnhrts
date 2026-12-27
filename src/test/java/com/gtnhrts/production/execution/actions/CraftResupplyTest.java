package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.TaskManager;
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
        assertTrue(waitForInventorySync(true, 5, 1, 1, 1, 1));
        assertTrue(waitForInventorySync(true, 1, 8, 4, 2, 1));
        assertFalse(waitForInventorySync(true, 0, 1, 1, 1, 1));
        assertFalse(waitForInventorySync(true, 0, 0, 1, 1, 1));
        assertTrue(waitForInventorySync(true, 1, 0, 1, 1, 1));
        assertFalse(waitForInventorySync(true, 5, 4, 4, 2, 1));
        assertFalse(waitForInventorySync(false, 5, 1, 1, 1, 1));
    }

    @Test
    void partialStationSyncDoesNotStartTheNextBatchOrInventOutput() {
        assertTrue(waitForInventorySync(false, 5, 3, 3, 21, 21));
        assertTrue(waitForInventorySync(false, 1, 60, 3, 21, 21));
        assertTrue(waitForInventorySync(false, 1, 63, 3, 21, 21));
        assertFalse(waitForInventorySync(false, 0, 63, 3, 21, 21));
        assertFalse(waitForInventorySync(false, 0, 12, 3, 21, 21));
        assertEquals(4, resolveCompletedBatches(12, 3, false));
        assertFalse(waitForInventorySync(false, 5, 12, 3, 21, 4));
    }

    @Test
    void emptyResultAndPartialReceiptsNeverCountAsACompletedBatch() {
        assertEquals(UNCONFIRMED, resolveCompletedBatches(0, 1, false));
        assertEquals(UNCONFIRMED, resolveCompletedBatches(3, 4, false));
        assertEquals(UNCONFIRMED, resolveCompletedBatches(5, 4, true));
        assertEquals(0, resolveCompletedBatches(0, 1, true));
        assertEquals(1, resolveCompletedBatches(4, 4, true));
        assertEquals(2, resolveCompletedBatches(8, 4, false));
    }

    @Test
    void replanOnlyWhenThePreviewWasMissingBeforeClickingTheResult() {
        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldReplanMissingCraftPreview(
                "Crafting recipe output did not appear for 虚空升级"));
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldReplanMissingCraftPreview(
                "Crafting recipe output did not appear in inventory for 虚空升级"));
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldReplanMissingCraftPreview(null));
    }

    @Test
    void lostWindowOnlyReopensLocallyBeforeAnOutputAttempt() {
        assertTrue(canReopenBeforeResultClick(-1, 0, true));
        assertFalse(canReopenBeforeResultClick(0, 6, true));
        assertFalse(canReopenBeforeResultClick(3, 0, true));
        assertFalse(canReopenBeforeResultClick(-1, 0, false));
    }

    @Test
    void mechanicalGtToolsUseShiftBatchWhileElectricOrLeavingToolsStaySingle() {
        assertFalse(requiresSinglePickupForTool(true, false, false));
        assertFalse(requiresSinglePickupForTool(false, false, false));
        assertTrue(requiresSinglePickupForTool(true, true, false));
        assertTrue(requiresSinglePickupForTool(true, false, true));
    }

    @Test
    void gtToolMayBreakOnlyWhenBatchExhaustsRemainingUses() {
        assertFalse(mayGtToolBreakOnBatch(false, 1, 1));
        assertFalse(mayGtToolBreakOnBatch(true, 10, 8));
        assertTrue(mayGtToolBreakOnBatch(true, 10, 10));
        assertTrue(mayGtToolBreakOnBatch(true, 1, 1));
        assertFalse(mayGtToolBreakOnBatch(true, 0, 1));
    }
}
