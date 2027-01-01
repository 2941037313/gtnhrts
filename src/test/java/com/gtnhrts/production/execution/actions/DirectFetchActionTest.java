package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class DirectFetchActionTest {
    private static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot");
    private static final ItemKey WATER = ItemKey.fluid("water");
    private static final BlockPos3 FEET = new BlockPos3(0, 64, 0);
    private static final BlockPos3 FIRST = FEET.offset(1, 0, 0);
    private static final BlockPos3 SECOND = FEET.offset(8, 0, 0);
    private static final BlockPos3 ME = WorldStation.AE2_WIRELESS_POS;
    private static final Map<BlockPos3, Map<ItemKey, Integer>> TWO_BOXES =
            Map.of(FIRST, Map.of(IRON, 32), SECOND, Map.of(IRON, 32));

    private static void receive(StorageFetchAction visit, ItemKey item, int before, int count, int amount) {
        visit.beginStorageMove(item, before, count, amount);
        assertTrue(visit.hasPendingTransfer());
        assertEquals(RUNNING, visit.confirmStorageMove(before));
        assertEquals(RUNNING, visit.confirmStorageMove(before + amount));
        assertEquals(DONE, visit.confirmStorageMove(before + amount));
        assertFalse(visit.hasPendingTransfer());
    }

    @Test void orderReturnsObserveOnlyConfirmedSolidWithdrawals() {
        var received = new java.util.LinkedHashMap<ItemKey, Integer>();
        var visit = new StorageFetchAction(FIRST, Map.of(IRON, 10, WATER, 1000));
        visit.onSolidReceipt((key, count) -> received.merge(key, count, Integer::sum));
        visit.beginStorageMove(IRON, 6, 4, 4);
        assertEquals(RUNNING, visit.confirmStorageMove(6));
        assertEquals(RUNNING, visit.confirmStorageMove(10));
        assertTrue(received.isEmpty(), "an unsettled move cannot authorize a return");
        assertEquals(DONE, visit.confirmStorageMove(10));
        assertEquals(Map.of(IRON, 4), received);
        receive(visit, WATER, 0, 1, 1000);
        assertEquals(Map.of(IRON, 4), received, "fluid containers have their own return protocol");
        visit.beginStorageMove(IRON, 10, 6, 6);
        for (int tick = 1; tick < 40; ++tick) assertEquals(RUNNING, visit.confirmStorageMove(10));
        assertEquals(FAILED, visit.confirmStorageMove(10));
        assertEquals(Map.of(IRON, 4), received);
    }

    @Test void takesExactly64FromTwo32ItemChestsWithPreexistingInventory() {
        var request = new DirectFetchAction(IRON, 64);
        assertEquals(FIRST, request.select(TWO_BOXES, FEET, p -> true));
        var first = request.beginVisit(FIRST, null);
        receive(first, IRON, 23, 32, 32);
        assertEquals(RUNNING, request.finishVisit(DONE, false, false));
        assertEquals(32, request.remaining());
        assertTrue(request.inventoryMatches(23, 55));
        assertFalse(request.inventoryMatches(23, 56));
        // Even if a cache refresh is late, the first box must not be dispatched again.
        assertEquals(SECOND, request.select(TWO_BOXES, FEET, p -> true));
        var second = request.beginVisit(SECOND, null);
        assertEquals(32, second.remainingUnits(IRON));
        receive(second, IRON, 55, 32, 32);
        assertEquals(DONE, request.finishVisit(DONE, false, false));
        assertEquals(0, request.remaining());
        assertTrue(request.inventoryMatches(23, 87));
        assertTrue(request.progress().contains("64"));
        assertNull(request.select(TWO_BOXES, FEET, p -> true));
    }

    @Test void staleEmptyOrContendedSourceCreditsOnlyTheMoveThatLanded() {
        var request = new DirectFetchAction(IRON, 64);
        var first = request.beginVisit(FIRST, FIRST.offset(0, 0, 1));
        assertEquals(RUNNING, request.finishVisit(DONE, false, false));
        assertEquals(64, request.remaining());
        assertEquals(Set.of(FIRST, FIRST.offset(0, 0, 1)), request.exhausted().get(IRON));
        assertThrows(IllegalStateException.class, () -> request.beginVisit(first.getChestPos(), null));
        var second = request.beginVisit(SECOND, null);
        receive(second, IRON, 4, 11, 11);
        assertEquals(RUNNING, request.finishVisit(DONE, false, false));
        assertEquals(53, request.remaining());
        assertTrue(request.progress().contains("11"));
        assertTrue(request.progress().contains("53"));
        assertNull(request.select(TWO_BOXES, FEET, p -> true));
        assertEquals(32, TWO_BOXES.get(SECOND).get(IRON));
    }

    @Test void changingAccessAndUnavailableTerminalCanOnlySelectAnUntriedReadableSource() {
        var request = new DirectFetchAction(IRON, 40);
        var stocks = Map.of(ME, Map.of(IRON, 40), FIRST, Map.of(IRON, 64), SECOND, Map.of(IRON, 32));
        assertEquals(ME, request.select(stocks, FEET, p -> true));
        var terminal = request.beginVisit(ME, null);
        terminal.beginWithdrawal(IRON, 8);
        assertEquals(RUNNING, terminal.resumeInterruptedTerminal(16, true));
        assertEquals(RUNNING, request.finishVisit(terminal.unavailable("offline"), false, false));
        assertEquals(Map.of(IRON, Set.of(ME)), request.exhausted());
        assertEquals(SECOND, request.select(stocks, FEET, p -> !FIRST.equals(p)));
        var other = request.beginVisit(SECOND, null);
        assertEquals(32, other.remainingUnits(IRON));
        receive(other, IRON, 16, 32, 32);
        assertEquals(DONE, request.finishVisit(DONE, false, false));
    }

    @Test void fluidCarrierCountAndMillibucketsMustNotBeInterchanged() {
        assertEquals(2304, DirectFetchAction.maximum(IRON));
        assertEquals(2304000, DirectFetchAction.maximum(WATER));
        var request = new DirectFetchAction(WATER, 1500);
        var first = request.beginVisit(FIRST, null);
        assertEquals(1, first.carriersNeeded(1500, 1000));
        receive(first, WATER, 3000, 1, 1000);
        assertEquals(1, first.getTotalFetchedCount());
        assertEquals(RUNNING, request.finishVisit(DONE, false, false));
        assertEquals(500, request.remaining());
        assertTrue(request.progress().contains("1000 mB"));
        assertTrue(request.progress().contains("500 mB"));
        var next = request.beginVisit(SECOND, null);
        assertEquals(0, next.carriersNeeded(500, 1000));
        assertEquals(2, next.carriersNeeded(500, 250));
        receive(next, WATER, 4000, 2, 500);
        assertEquals(DONE, request.finishVisit(DONE, false, false));
        // Production may decant the last vessel. The direct cap must not change that policy.
        assertEquals(2, new StorageFetchAction(FIRST, Map.of(WATER, 1500)).carriersNeeded(1500, 1000));
    }

    @Test void onlyRetryTheTwoMissingItemsAfterAPartialReceipt() {
        var request = new DirectFetchAction(IRON, 10);
        var visit = request.beginVisit(FIRST, null);
        receive(visit, IRON, 5, 8, 8);
        assertEquals(RUNNING, request.finishVisit(DONE, false, false));
        request.retryPartial(false, 56);
        var retry = request.beginVisit(FIRST, null);
        assertEquals(2, retry.remainingUnits(IRON));
        assertEquals(RUNNING, request.finishVisit(DONE, false, false));
        request.retryPartial(false, 56);
        assertEquals(SECOND, request.select(TWO_BOXES, FEET, p -> true));
        receive(request.beginVisit(SECOND, null), IRON, 13, 2, 2);
        assertEquals(DONE, request.finishVisit(DONE, false, false));
        assertTrue(request.inventoryMatches(5, 15));
    }

    @Test void aPartialWaveIsNeverReportedAsCompleteWhenTheBagIsFull() {
        var request = new DirectFetchAction(IRON, 64);
        var visit = request.beginVisit(FIRST, null);
        receive(visit, IRON, 17, 5, 5);
        assertEquals(FAILED, request.finishVisit(DONE, false, true));
        assertTrue(request.getFailureReason().contains("59"));
        assertNull(request.select(TWO_BOXES, FEET, p -> true));
        assertThrows(IllegalStateException.class, () -> request.beginVisit(SECOND, null));
    }

    @Test void unresolvedWindowClickCannotTriggerAnotherSourceOrAcceptALateReply() {
        var request = new DirectFetchAction(IRON, 64);
        var visit = request.beginVisit(FIRST, null);
        visit.beginStorageMove(IRON, 12, 32, 32);
        assertNull(request.select(TWO_BOXES, FEET, p -> true));
        for (int i = 1; i < 40; i++) assertEquals(RUNNING, visit.confirmStorageMove(18));
        assertEquals(FAILED, visit.confirmStorageMove(18));
        assertEquals(FAILED, visit.confirmStorageMove(44));
        assertFalse(visit.canTryOtherStorage());
        assertThrows(ClickReceipts.Hold.class, () -> request.finishVisit(FAILED, false, false));
        assertEquals(64, request.remaining());
        assertNull(request.select(TWO_BOXES, FEET, p -> true));
    }

    @Test void pendingAe2CannotBeReclassifiedAsAnOfflineSource() {
        var request = new DirectFetchAction(IRON, 64);
        var terminal = request.beginVisit(ME, null);
        terminal.beginWithdrawal(IRON, 2);
        assertEquals(FAILED, terminal.unavailable("offline"));
        assertFalse(terminal.canTryOtherStorage());
        assertThrows(ClickReceipts.Hold.class, () -> request.finishVisit(FAILED, false, false));
        assertNull(request.select(TWO_BOXES, FEET, p -> true));
        assertThrows(IllegalStateException.class, () -> request.beginVisit(FIRST, null));
    }

    @Test void aWholeDrawerStackMayArriveInTwoSlotUpdates() {
        var partial = new StorageFetchAction.DrawerWithdrawal(IRON, 5, 0, 90, 64);
        for (int i = 0; i < 20; i++)
            assertEquals(StorageFetchAction.DrawerReceipt.WAIT, partial.check(30, 0, 26));
        assertEquals(StorageFetchAction.DrawerReceipt.RECEIVED, partial.check(69, 0, 26));
        var inconsistent = new StorageFetchAction.DrawerWithdrawal(WATER, 0, 1, 7, 250);
        assertEquals(StorageFetchAction.DrawerReceipt.UNCERTAIN, inconsistent.check(1000, 1, 6));
    }

    @Test void overdeliveryOrAnUnsettledCursorStopsTheRequest() {
        var request = new DirectFetchAction(WATER, 400);
        var visit = request.beginVisit(ME, null);
        visit.beginWithdrawal(WATER, 200);
        assertEquals(FAILED, visit.resumeInterruptedTerminal(1200, true));
        assertEquals(400, request.remaining());
        assertThrows(ClickReceipts.Hold.class, () -> request.finishVisit(FAILED, false, false));
        var other = new DirectFetchAction(IRON, 64);
        other.beginVisit(FIRST, null);
        assertThrows(ClickReceipts.Hold.class, () -> other.finishVisit(DONE, true, false));
        assertNull(other.select(TWO_BOXES, FEET, p -> true));
    }

    @Test void cancellationAndChangingSnapshotsNeverCreateAnUnboundedRoute() {
        var request = new DirectFetchAction(IRON, 1);
        request.beginVisit(FIRST, null);
        request.cancel(null);
        assertNull(request.select(TWO_BOXES, FEET, p -> true));
        assertEquals(FAILED, request.finishVisit(DONE, false, false));
        var stale = new DirectFetchAction(IRON, 1);
        for (int i = 0; i < DirectFetchAction.MAX_VISITS; i++) {
            stale.beginVisit(FIRST.offset(0, 0, i), null);
            assertEquals(RUNNING, stale.finishVisit(DONE, false, false));
        }
        assertNull(stale.select(TWO_BOXES, FEET, p -> true));
        assertEquals(1, stale.remaining());
    }
}
