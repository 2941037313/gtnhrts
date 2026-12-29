package com.gtnhrts.rts.step1.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.ledger.Reservation;
import com.gtnhrts.rts.api.ledger.ReservationState;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageCodes;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageService;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * S02 and S06 storage-transfer coverage through the real command -> TaskService -> scheduler ->
 * automation.fetch/deposit handler -> StorageFlowOrchestrator -> TransferExecutor -> WindowExecutor
 * stack with a fake bridge that really applies clicks to chest/player/cursor cells.
 */
final class Step1StorageTransferTest {

    private static TaskView runCheck(Step1StorageHarness h) {
        CommandResult accepted = h.check();
        assertTrue(accepted.accepted(), accepted.code() + " " + accepted.messageKey());
        TaskId taskId = h.taskId(accepted);
        h.runTask(taskId, 60);
        return h.task(taskId);
    }

    private static TaskView runTransfer(Step1StorageHarness h, CommandResult accepted, int maxTicks) {
        assertTrue(accepted.accepted(), "transfer command rejected: " + accepted.code() + " " + accepted.messageKey());
        TaskId taskId = h.taskId(accepted);
        h.runTask(taskId, maxTicks);
        return h.task(taskId);
    }

    private static long chestStone(Step1StorageHarness h) {
        return Step1StorageHarness.total(h.chestCells(0), Step1StorageHarness.STONE);
    }

    private static long playerStone(Step1StorageHarness h) {
        return Step1StorageHarness.total(h.playerCells(), Step1StorageHarness.STONE);
    }

    private static void assertNoDuplicateOps(Step1StorageHarness h) {
        Set<String> ids = new HashSet<>();
        for (com.gtnhrts.rts.api.interact.ClickOp op : h.bridge.ops()) {
            assertTrue(ids.add(op.opId()), "duplicate click op id " + op.opId());
        }
    }

    @Test
    void s02_fetch7ThenDeposit3ConservesChestPlayerCursor() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        assertEquals(TaskState.COMPLETED, runCheck(h).state());
        assertEquals(64, h.service().storageStock().get(Step1StorageHarness.STONE));
        assertEquals(0L, h.bridge.cursor.count);
        long revisionAfterCheck = h.service().stockRevision();
        assertEquals(1L, revisionAfterCheck);
        h.resetBridgeCounters();

        // fetch 7: chest 64 -> 57, player 0 -> 7, cursor 0
        CommandResult fetch = h.fetch(h.chestId(0), Step1StorageHarness.STONE, 7);
        TaskId fetchId = h.taskId(fetch);
        TaskView fetchView = runTransfer(h, fetch, 120);
        assertEquals(TaskState.COMPLETED, fetchView.state(), String.valueOf(fetchView.failure()));
        assertEquals(57L, chestStone(h));
        assertEquals(7L, playerStone(h));
        assertEquals(0, h.bridge.cursor.count, "cursor must be empty after fetch");
        assertEquals(1, h.bridge.activations, "one window open for the fetch");
        assertEquals(1, h.bridge.closedCount);
        assertFalse(h.bridge.owned);
        assertEquals(9, h.bridge.sentOps, "whole-stack pickup + 7 single places + remainder back");
        assertNoDuplicateOps(h);
        Step1StorageService stock = h.service();
        assertTrue(stock.known());
        assertEquals(2L, stock.stockRevision());
        assertEquals(Map.of(Step1StorageHarness.STONE, 7), stock.playerStock());
        assertEquals(Map.of(Step1StorageHarness.STONE, 57), stock.storageStock());
        assertEquals(Map.of(Step1StorageHarness.STONE, 64), stock.confirmedStock());
        assertEquals(57, stock.confirmedByStorage().get(h.chestId(0)).get(Step1StorageHarness.STONE));
        assertEquals("step1.storage.transfer", stock.observation().source());
        // Real reservation ledger tracked the fetch against the chest slot and, once the task is
        // complete (receipt + conservation verified), settled the loaded part as CONFIRMED so the
        // fulfilled stock no longer locks availability for the following deposit.
        List<Reservation> reservations = h.ledger.reservations(fetchId);
        assertEquals(1, reservations.size());
        Reservation reservation = reservations.get(0);
        assertEquals(7L, reservation.reservedAmount());
        assertEquals(7L, reservation.confirmedAmount(), "completed fetch confirms its own loaded reservation");
        assertEquals(0L, reservation.loadedAmount(), "confirm moves the arrived amount out of loaded");
        assertEquals(0L, reservation.remaining());
        assertEquals(ReservationState.CONFIRMED, reservation.state());

        // deposit 3: player 7 -> 4, chest 57 -> 60, cursor 0
        CommandResult deposit = h.deposit(h.chestId(0), Step1StorageHarness.STONE, 3);
        TaskId depositId = h.taskId(deposit);
        TaskView depositView = runTransfer(h, deposit, 120);
        assertEquals(TaskState.COMPLETED, depositView.state(), String.valueOf(depositView.failure()));
        assertEquals(60L, chestStone(h));
        assertEquals(4L, playerStone(h));
        assertEquals(0, h.bridge.cursor.count, "cursor must be empty after deposit");
        assertEquals(2, h.bridge.activations, "one more window open for the deposit");
        assertEquals(2, h.bridge.closedCount);
        assertEquals(14, h.bridge.sentOps, "deposit: whole pickup + 3 single places + remainder back");
        assertNoDuplicateOps(h);
        assertTrue(stock.known());
        assertEquals(3L, stock.stockRevision());
        assertEquals(Map.of(Step1StorageHarness.STONE, 4), stock.playerStock());
        assertEquals(Map.of(Step1StorageHarness.STONE, 60), stock.storageStock());
        assertEquals(Map.of(Step1StorageHarness.STONE, 64), stock.confirmedStock());
        assertFalse(depositId.equals(fetchId));
        assertTrue(h.ledger.reservations(depositId).isEmpty(), "deposit uses in-flight notes, not stock reservations");
        // Inventory state visible in the user's task list: both completed, no retries.
        assertEquals(TaskState.COMPLETED, h.task(fetchId).state());
        assertEquals(TaskState.COMPLETED, h.task(depositId).state());
    }

    @Test
    void halfStackFetchAndPartialDestinationDepositConserveExactCounts() {
        // 32 from 64 uses the half-stack gesture (right-click pickup, one place).
        Step1StorageHarness half = new Step1StorageHarness();
        half.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        assertEquals(TaskState.COMPLETED, runCheck(half).state());
        half.resetBridgeCounters();
        TaskView fetched = runTransfer(half, half.fetch(half.chestId(0), Step1StorageHarness.STONE, 32), 120);
        assertEquals(TaskState.COMPLETED, fetched.state(), String.valueOf(fetched.failure()));
        assertEquals(32L, chestStone(half));
        assertEquals(32L, playerStone(half));
        assertEquals(0, half.bridge.cursor.count);
        assertEquals(2, half.bridge.sentOps, "half-stack pickup + one place");
        assertEquals(2, half.bridge.ops().size());
        assertEquals(com.gtnhrts.rts.api.interact.ClickKind.PICKUP, half.bridge.ops().get(0).kind());
        assertEquals(1, half.bridge.ops().get(0).button(), "right-click pickup takes half");
        TaskView deposited = runTransfer(half, half.deposit(half.chestId(0), Step1StorageHarness.STONE, 32), 120);
        assertEquals(TaskState.COMPLETED, deposited.state(), String.valueOf(deposited.failure()));
        assertEquals(64L, chestStone(half));
        assertEquals(0L, playerStone(half));
        assertEquals(0, half.bridge.cursor.count);
        assertEquals(4, half.bridge.sentOps, "deposit of a whole stack is pickup+place");
        assertEquals(2, half.bridge.activations);
        assertEquals(2, half.bridge.closedCount);
        assertTrue(half.service().known());
        assertEquals(Map.of(Step1StorageHarness.STONE, 64), half.service().confirmedStock());

        // Destination slot already holds a partial stack: chest 10 -> fetch 7 -> 3 -> deposit 7 -> 10.
        Step1StorageHarness partial = new Step1StorageHarness();
        partial.chestPut(0, 0, Step1StorageHarness.STONE, 10);
        assertEquals(TaskState.COMPLETED, runCheck(partial).state());
        partial.resetBridgeCounters();
        TaskView p1 = runTransfer(partial, partial.fetch(partial.chestId(0), Step1StorageHarness.STONE, 7), 140);
        assertEquals(TaskState.COMPLETED, p1.state(), String.valueOf(p1.failure()));
        assertEquals(3L, chestStone(partial));
        assertEquals(7L, playerStone(partial));
        assertEquals(0, partial.bridge.cursor.count);
        TaskView p2 = runTransfer(partial, partial.deposit(partial.chestId(0), Step1StorageHarness.STONE, 7), 140);
        assertEquals(TaskState.COMPLETED, p2.state(), String.valueOf(p2.failure()) + " trace=" + partial.bridge.trace
                + " log=" + partial.intentLog.records);
        assertEquals(10L, chestStone(partial));
        assertEquals(0L, playerStone(partial));
        assertEquals(0, partial.bridge.cursor.count);
        assertEquals(Map.of(Step1StorageHarness.STONE, 10), partial.service().confirmedStock());

        // Source is exactly the requested stack: pickup+place only, chest becomes empty.
        Step1StorageHarness exact = new Step1StorageHarness();
        exact.chestPut(0, 0, Step1StorageHarness.STONE, 7);
        assertEquals(TaskState.COMPLETED, runCheck(exact).state());
        exact.resetBridgeCounters();
        TaskView e1 = runTransfer(exact, exact.fetch(exact.chestId(0), Step1StorageHarness.STONE, 7), 120);
        assertEquals(TaskState.COMPLETED, e1.state(), String.valueOf(e1.failure()));
        assertEquals(0L, chestStone(exact));
        assertEquals(7L, playerStone(exact));
        assertEquals(2, exact.bridge.sentOps);
        assertEquals(Map.of(Step1StorageHarness.STONE, 7), exact.service().confirmedStock());
    }

    @Test
    void fullPlayerInventoryFailsCapacityBeforeOpeningAnyWindow() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 7);
        for (int slot = 0; slot < 36; slot++) h.playerPut(slot, Step1StorageHarness.COBBLE, 64);
        assertEquals(TaskState.COMPLETED, runCheck(h).state());
        h.resetBridgeCounters();
        long revisionBefore = h.service().stockRevision();
        TaskView view = runTransfer(h, h.fetch(h.chestId(0), Step1StorageHarness.STONE, 7), 40);
        assertEquals(TaskState.FAILED, view.state());
        assertEquals(Step1StorageCodes.RES_CAPACITY, view.failure().code());
        assertEquals(Step1StorageCodes.REASON_CAPACITY, view.failure().messageKey());
        assertEquals(0, h.bridge.activations, "no window is opened for an impossible move");
        assertEquals(0, h.bridge.sentOps);
        assertEquals(7L, chestStone(h));
        assertEquals(0L, Step1StorageHarness.total(h.playerCells(), Step1StorageHarness.STONE));
        assertEquals(36L * 64L, Step1StorageHarness.total(h.playerCells(), Step1StorageHarness.COBBLE));
        assertTrue(h.service().known(), "an unchanged stock stays confirmed after a pre-flight failure");
        assertEquals(revisionBefore, h.service().stockRevision());
        assertEquals(Map.of(Step1StorageHarness.STONE, 7, Step1StorageHarness.COBBLE, 36 * 64),
                h.service().confirmedStock());
    }

    @Test
    void fullChestRejectsDepositWithCapacityAndKeepsBothSides() {
        Step1StorageHarness h = new Step1StorageHarness();
        for (int slot = 0; slot < 27; slot++) h.chestPut(0, slot, Step1StorageHarness.COBBLE, 64);
        h.playerPut(0, Step1StorageHarness.STONE, 7);
        assertEquals(TaskState.COMPLETED, runCheck(h).state());
        h.resetBridgeCounters();
        assertEquals(7, h.service().playerStock().get(Step1StorageHarness.STONE));
        TaskView view = runTransfer(h, h.deposit(h.chestId(0), Step1StorageHarness.STONE, 3), 40);
        assertEquals(TaskState.FAILED, view.state());
        assertEquals(Step1StorageCodes.RES_CAPACITY, view.failure().code());
        assertEquals(0, h.bridge.activations);
        assertEquals(0, h.bridge.sentOps);
        assertEquals(7L, playerStone(h), "player stock unchanged");
        assertEquals(27L * 64L, Step1StorageHarness.total(h.chestCells(0), Step1StorageHarness.COBBLE));
        assertEquals(0L, chestStone(h));
        assertTrue(h.service().known());
        assertEquals(7, h.service().playerStock().get(Step1StorageHarness.STONE));
    }

    @Test
    void cursorOccupiedFailsWithoutMovingChestItemsAndRestoresCursorWithoutLoss() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        assertEquals(TaskState.COMPLETED, runCheck(h).state());
        h.resetBridgeCounters();
        h.bridge.cursor.set(Step1StorageHarness.DIRT, 5);
        TaskView view = runTransfer(h, h.fetch(h.chestId(0), Step1StorageHarness.STONE, 7), 120);
        assertEquals(TaskState.FAILED, view.state());
        assertEquals("RTS-INT-016", view.failure().code(), "gesture is refused while the cursor holds items");
        assertEquals(64L, chestStone(h), "no chest item moved");
        assertEquals(0L, playerStone(h), "no stone entered the player inventory");
        assertEquals(0, h.bridge.cursor.count, "cursor restored to a legal slot before closing");
        assertEquals(5L, Step1StorageHarness.total(h.playerCells(), Step1StorageHarness.DIRT),
                "the cursor stack was restored, not dropped or duplicated");
        assertEquals(1, h.bridge.activations);
        assertEquals(1, h.bridge.closedCount);
        assertEquals(1, h.bridge.sentOps, "only the restore place click; no transfer click was sent");
        assertTrue(h.service().known());
        assertEquals(5, h.service().playerStock().get(Step1StorageHarness.DIRT));
        assertEquals(64, h.service().storageStock().get(Step1StorageHarness.STONE));
        assertEquals(5, h.service().confirmedStock().get(Step1StorageHarness.DIRT));
    }

    @Test
    void rejectedClickCancelsWithInt008WithoutRetryOrChange() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        assertEquals(TaskState.COMPLETED, runCheck(h).state());
        h.resetBridgeCounters();
        h.bridge.clickMode = "reject";
        TaskView view = runTransfer(h, h.fetch(h.chestId(0), Step1StorageHarness.STONE, 7), 120);
        assertEquals(TaskState.FAILED, view.state());
        assertEquals("RTS-INT-008", view.failure().code());
        assertEquals(1, h.bridge.sentOps, "a rejected click is never retried");
        assertEquals(64L, chestStone(h));
        assertEquals(0L, playerStone(h));
        assertEquals(0, h.bridge.cursor.count);
        assertEquals(1, h.bridge.closedCount);
        assertTrue(h.service().known(), "a confirmed terminal re-reads both sides");
        assertEquals(64, h.service().storageStock().get(Step1StorageHarness.STONE));
        assertTrue(h.service().playerStock().isEmpty());
    }

    @Test
    void clickTimeoutLeavesTaskNeedsAttentionAndStockUnknownWithoutReplay() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        assertEquals(TaskState.COMPLETED, runCheck(h).state());
        h.resetBridgeCounters();
        h.bridge.clickMode = "timeout";
        CommandResult accepted = h.fetch(h.chestId(0), Step1StorageHarness.STONE, 7);
        TaskId taskId = h.taskId(accepted);
        h.runTask(taskId, 160);
        TaskView view = h.task(taskId);
        assertEquals(TaskState.NEEDS_ATTENTION, view.state());
        assertEquals("RTS-CORE-009", view.failure().code(), "the scheduler marks UNCERTAIN instructions");
        assertEquals(1, h.bridge.sentOps, "one click only; the timeout is never resent");
        assertEquals(64L, chestStone(h));
        assertEquals(0L, playerStone(h));
        assertEquals(0, h.bridge.cursor.count);
        assertFalse(h.service().known(), "uncertain outcome must not keep stale stock as known");
        assertTrue(h.service().confirmedStock().isEmpty());
        assertTrue(h.service().playerStock().isEmpty());
        assertTrue(h.service().confirmedByStorage().isEmpty());
        assertEquals(Step1StorageCodes.RES_UNCERTAIN, h.service().unknownReasonKey());
        // No automatic retry or replay on later ticks.
        h.tickTimes(40);
        assertEquals(1, h.bridge.sentOps);
        assertEquals(TaskState.NEEDS_ATTENTION, h.task(taskId).state());
        assertEquals(64L, chestStone(h));
        assertEquals(0L, playerStone(h));
    }

    @Test
    void lostWindowDuringTransferIsUncertainAndPreservesCursorScene() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        assertEquals(TaskState.COMPLETED, runCheck(h).state());
        h.resetBridgeCounters();
        h.bridge.loseAfterClicks = 1;
        CommandResult accepted = h.fetch(h.chestId(0), Step1StorageHarness.STONE, 7);
        TaskId taskId = h.taskId(accepted);
        h.runTask(taskId, 160);
        TaskView view = h.task(taskId);
        assertEquals(TaskState.NEEDS_ATTENTION, view.state());
        assertEquals("RTS-CORE-009", view.failure().code());
        assertEquals(1, h.bridge.sentOps, "no second click after the window is lost");
        assertEquals(0, h.bridge.closedCount, "a lost/window not owned by automation is not force-closed");
        assertEquals(0L, chestStone(h), "the pickup click took the stack into the cursor");
        assertEquals(64L, h.bridge.cursor.count, "items stay on the cursor (scene preserved, not dropped)");
        assertEquals(0L, playerStone(h));
        assertFalse(h.service().known());
        assertEquals(Step1StorageCodes.RES_UNCERTAIN, h.service().unknownReasonKey());
        assertTrue(h.bridge.activations >= 1, "the window was opened before it was lost");
    }

    @Test
    void insufficientStockFailsBeforeAnyWindowAndUnknownStockRefusesToMove() {
        // Fetch more than the chest holds: fails RTS-RES-002 with zero clicks.
        Step1StorageHarness short_ = new Step1StorageHarness();
        short_.chestPut(0, 0, Step1StorageHarness.STONE, 3);
        assertEquals(TaskState.COMPLETED, runCheck(short_).state());
        short_.resetBridgeCounters();
        TaskView fetchShort = runTransfer(short_, short_.fetch(short_.chestId(0), Step1StorageHarness.STONE, 7), 40);
        assertEquals(TaskState.FAILED, fetchShort.state());
        assertEquals(Step1StorageCodes.RES_INSUFFICIENT, fetchShort.failure().code());
        assertEquals(Step1StorageCodes.REASON_INSUFFICIENT, fetchShort.failure().messageKey());
        assertEquals(0, short_.bridge.activations);
        assertEquals(0, short_.bridge.sentOps);
        assertEquals(3L, chestStone(short_));
        assertTrue(short_.service().known(), "nothing moved, stock stays confirmed");

        // Deposit more than the player holds: fails RTS-RES-002 with zero clicks.
        Step1StorageHarness depositShort = new Step1StorageHarness();
        depositShort.playerPut(0, Step1StorageHarness.STONE, 2);
        assertEquals(TaskState.COMPLETED, runCheck(depositShort).state());
        depositShort.resetBridgeCounters();
        TaskView depositView = runTransfer(depositShort,
                depositShort.deposit(depositShort.chestId(0), Step1StorageHarness.STONE, 3), 40);
        assertEquals(TaskState.FAILED, depositView.state());
        assertEquals(Step1StorageCodes.RES_INSUFFICIENT, depositView.failure().code());
        assertEquals(0, depositShort.bridge.activations);
        assertEquals(0, depositShort.bridge.sentOps);
        assertEquals(2L, playerStone(depositShort));

        // Unknown stock: fetch is accepted as a task but refuses to open/click and reports RTS-RES-001.
        Step1StorageHarness unknown = new Step1StorageHarness();
        unknown.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        unknown.fakeStorage.playerReadable = false;
        assertEquals(TaskState.FAILED, runCheck(unknown).state());
        unknown.resetBridgeCounters();
        assertFalse(unknown.service().known());
        TaskView unknownView = runTransfer(unknown,
                unknown.fetch(unknown.chestId(0), Step1StorageHarness.STONE, 7), 40);
        assertEquals(TaskState.FAILED, unknownView.state());
        assertEquals("RTS-RES-001", unknownView.failure().code());
        assertEquals(Step1StorageCodes.REASON_STOCK_UNKNOWN, unknownView.failure().messageKey());
        assertEquals(0, unknown.bridge.activations);
        assertEquals(0, unknown.bridge.sentOps);
        assertEquals(64L, chestStone(unknown), "nothing is moved while stock is unknown");
        assertFalse(unknown.service().known());
        assertEquals("RTS-RES-001", unknown.service().unknownReasonKey());
    }

    @Test
    void unreachableStorageBecomingUnavailableBeforeRunFailsWithoutClicking() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        assertEquals(TaskState.COMPLETED, runCheck(h).state());
        h.resetBridgeCounters();
        CommandResult accepted = h.fetch(h.chestId(0), Step1StorageHarness.STONE, 7);
        assertTrue(accepted.accepted());
        TaskId taskId = h.taskId(accepted);
        h.stations.hideTarget(h.chestId(0));
        h.runTask(taskId, 40);
        TaskView view = h.task(taskId);
        assertEquals(TaskState.FAILED, view.state());
        assertEquals(Step1StorageCodes.INT_TARGET, view.failure().code());
        assertEquals(0, h.bridge.activations);
        assertEquals(0, h.bridge.sentOps);
        assertEquals(64L, chestStone(h));
        assertFalse(h.service().known(), "a target that became unreachable makes stock unknown");
        assertEquals(Step1StorageCodes.INT_TARGET, h.service().unknownReasonKey());
    }

    @Test
    void exactNbtKeysMoveOnlyTheRequestedVariant() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.WOOL_PLAIN, 10);
        h.chestPut(0, 1, Step1StorageHarness.WOOL_NBT, 5);
        assertEquals(TaskState.COMPLETED, runCheck(h).state());
        h.resetBridgeCounters();
        assertEquals(Map.of(Step1StorageHarness.WOOL_PLAIN, 10, Step1StorageHarness.WOOL_NBT, 5),
                h.service().storageStock());

        TaskView fetched = runTransfer(h, h.fetch(h.chestId(0), Step1StorageHarness.WOOL_NBT, 2), 120);
        assertEquals(TaskState.COMPLETED, fetched.state(), String.valueOf(fetched.failure()));
        // The plain wool stack is untouched; only the NBT variant moved.
        assertEquals(10L, Step1StorageHarness.total(h.chestCells(0), Step1StorageHarness.WOOL_PLAIN));
        assertEquals(3L, Step1StorageHarness.total(h.chestCells(0), Step1StorageHarness.WOOL_NBT));
        assertEquals(2L, Step1StorageHarness.total(h.playerCells(), Step1StorageHarness.WOOL_NBT));
        assertEquals(0L, Step1StorageHarness.total(h.playerCells(), Step1StorageHarness.WOOL_PLAIN));
        Map<ResourceKey, Integer> confirmed = h.service().confirmedStock();
        assertEquals(10, confirmed.get(Step1StorageHarness.WOOL_PLAIN));
        assertEquals(5, confirmed.get(Step1StorageHarness.WOOL_NBT));
        assertFalse(Step1StorageHarness.WOOL_PLAIN.canonical()
                .equals(Step1StorageHarness.WOOL_NBT.canonical()));

        TaskView deposited = runTransfer(h, h.deposit(h.chestId(0), Step1StorageHarness.WOOL_NBT, 2), 120);
        assertEquals(TaskState.COMPLETED, deposited.state(), String.valueOf(deposited.failure()));
        assertEquals(10L, Step1StorageHarness.total(h.chestCells(0), Step1StorageHarness.WOOL_PLAIN));
        assertEquals(5L, Step1StorageHarness.total(h.chestCells(0), Step1StorageHarness.WOOL_NBT));
        assertEquals(0L, Step1StorageHarness.total(h.playerCells(), Step1StorageHarness.WOOL_NBT));
        assertEquals(0, h.bridge.cursor.count);
        assertEquals(Map.of(Step1StorageHarness.WOOL_PLAIN, 10, Step1StorageHarness.WOOL_NBT, 5),
                h.service().confirmedStock());
    }
}
