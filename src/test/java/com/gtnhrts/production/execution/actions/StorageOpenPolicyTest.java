package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.open.StorageOpenPolicy;
import com.gtnhrts.world.PortableGrid;
import com.gtnhrts.interaction.window.HeadlessContainerHelper.LatePopupPolicy;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StorageOpenPolicyTest {
    @Test void backpackArrivingAfterSevenSecondsStillBelongsToTheSameRequest() {
        for (var grid : java.util.List.of(PortableGrid.WORN, PortableGrid.BACKPACK)) {
            int ticks = WalkAndOpenAction.portableWaitTicks(grid);
            long budget = LatePopupPolicy.storageBudgetMs(ticks);
            assertTrue(ticks > 140 && LatePopupPolicy.isPending(5000L, 12000L, budget));
            assertFalse(LatePopupPolicy.isPending(5000L, 5001L + budget, budget));
        }
    }

    @Test
    void delayedWindowIsAssociatedOnlyWithTheLongerStorageAttempt() {
        long start = 5000L, arrival = start + 4000L;
        assertFalse(LatePopupPolicy.shouldArmSuppression(start, arrival));
        long budget = LatePopupPolicy.storageBudgetMs(new StorageOpenPolicy(40, 3).timeout(1));
        assertTrue(LatePopupPolicy.isPending(start, arrival, budget));
        assertFalse(LatePopupPolicy.isPending(start, start + budget + 1, budget));
        assertFalse(LatePopupPolicy.isPending(0, arrival, budget));
        assertTrue(LatePopupPolicy.isPlayerOpen(true, true, true, true, false));
    }
    @Test
    void growsWaitForNetworkLatencyAndStopsAfterExactlyThreeRetries() {
        var policy = new StorageOpenPolicy(40, 3);
        for (int sent = 1; sent <= 4; ++sent) {
            assertEquals(40 * sent, policy.timeout(sent - 1));
            assertEquals(sent < 4, policy.retry(sent, false));
            assertFalse(policy.retry(sent, true));
        }
    }

    @Test
    void invalidConfigCannotEnableInfiniteRetriesOrInstantTimeouts() {
        var fast = new StorageOpenPolicy(-5, -1);
        assertEquals(10, fast.timeout(0));
        assertFalse(fast.retry(1, false));
        var slow = new StorageOpenPolicy(Integer.MAX_VALUE, Integer.MAX_VALUE);
        assertEquals(200, slow.timeout(0));
        assertEquals(200, slow.timeout(5));
        assertFalse(slow.retry(6, false));
    }

    @Test void fullCoverVisitRequestsOneSafeDetourAndNeverLoops() {
        var space = new WalkAndOpenAction.CoverSpace();
        assertTrue(WalkAndOpenAction.CoverSpace.FULL.contains("请腾出一格"));
        var running = IExecutionStep.Status.RUNNING;
        var failed = IExecutionStep.Status.FAILED;
        assertEquals(failed, space.blocked(false, true, true));
        assertEquals(failed, space.blocked(true, false, true));
        assertEquals(failed, space.blocked(true, true, false));
        assertEquals(running, space.blocked(true, true, true));
        assertEquals(failed, space.blocked(true, true, true));
        space.ready();
        assertEquals(running, space.blocked(true, true, true));
    }

    @Test void coverOffloadLeavesToolsCarriersFuelAndAllOrderInputsInPlace() {
        assertTrue(StorageDepositAction.coverJunk(9, false, false, false, false, false));
        assertFalse(StorageDepositAction.coverJunk(8, false, false, false, false, false));
        assertFalse(StorageDepositAction.coverJunk(36, false, false, false, false, false));
        for (int i = 0; i < 5; i++) {
            assertFalse(StorageDepositAction.coverJunk(35, i == 0, i == 1, i == 2, i == 3, i == 4));
        }
    }
}
