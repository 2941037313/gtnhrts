package com.gtnhrts.rts.step1.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.TaskAction;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskOutcome;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.ledger.Reservation;
import com.gtnhrts.rts.api.ledger.ReservationKind;
import com.gtnhrts.rts.api.ledger.ReservationRequest;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageCodes;
import com.gtnhrts.rts.automation.step1.storage.Step1StorageService;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Minimal safe recovery (S07): cancelling a legacy RECOVERING order releases the STOCK reservations
 * attributable to it (loaded part confirmed as arrived, unconfirmed remainder released), while
 * reservations of other tasks and unknown outcomes stay held. Also verifies that storage commands
 * do not start while a crafting order is active (single-window mutual exclusion).
 */
final class Step1StorageRecoveryTest {

    private static final String ORDER_KIND = "step1.craft_order";
    private static final String ORDER_TITLE = "rts.automation.step1.order.title";
    private static final Set<Step1StorageHarness> REGISTERED =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /** The W3 harness registers only storage drivers; register a no-op order driver for fixtures. */
    private static void ensureOrderKind(Step1StorageHarness h) {
        if (!REGISTERED.add(h)) return;
        h.tasks.registerDriver(new TaskDriver() {
            private final TaskKind kind = TaskKind.of(ORDER_KIND);
            @Override public TaskKind kind() { return kind; }
            @Override public void onStart(TaskContext c) { }
            @Override public void onTick(TaskContext c) { c.await("fixture", c.tick() + 1_000L); }
            @Override public void onInstructionResult(TaskContext c, InstructionResult r) { }
            @Override public void onPause(TaskContext c) { }
            @Override public void onResume(TaskContext c) { }
            @Override public void onCancel(TaskContext c) { }
            @Override public void onRecover(TaskContext c, RecoveryReport report) { }
        });
    }

    private static TaskIdRec created(Step1StorageHarness h) {
        ensureOrderKind(h);
        TaskOutcome outcome = h.tasks.create(new TaskSpec(TaskKind.of(ORDER_KIND), ORDER_TITLE, null,
                Map.of("recipeId", "vanilla:test", "goalKey", "minecraft:furnace@0")));
        assertTrue(outcome.accepted(), "order fixture task must be created: " + outcome);
        return new TaskIdRec(outcome.taskId(), outcome.revision());
    }

    private record TaskIdRec(com.gtnhrts.rts.api.core.TaskId id, long revision) {
    }

    private static Reservation reserve(Step1StorageHarness h, com.gtnhrts.rts.api.core.TaskId taskId,
            long amount) {
        return reserve(h, taskId, amount, 0);
    }

    private static Reservation reserve(Step1StorageHarness h, com.gtnhrts.rts.api.core.TaskId taskId,
            long amount, int slot) {
        // The ledger only reserves from an observed snapshot; read the chest once (read-only).
        h.ledger.observe(h.service().storage().snapshot(h.chestRef(0)));
        ReservationRequest request = new ReservationRequest(taskId, ReservationKind.STOCK,
                MatchMode.EXACT, ResourceAmount.items(Step1StorageHarness.STONE, amount),
                new SlotRef(new StorageId(h.chestId(0)), slot), false, 0L);
        return h.ledger.reserve(request, h.ticker.tick());
    }

    @Test
    void cancellingRecoveringOrderConfirmsLoadedStockAndReleasesUnconfirmedRemainder() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        CommandResultOk check = checkStock(h);
        assertTrue(check.ok());

        TaskIdRec order = created(h);
        Reservation loaded = reserve(h, order.id(), 8L);
        loaded = h.ledger.markLoaded(loaded.id(), 8L, h.ticker.tick());
        assertEquals(8L, loaded.remaining());
        TaskView view = h.task(order.id());
        assertTrue(h.tasks.runtime().markRecovering(order.id(), view.revision()));
        TaskOutcome cancelled = h.tasks.apply(order.id(), TaskAction.CANCEL,
                h.task(order.id()).revision());
        assertTrue(cancelled.accepted());
        assertEquals(TaskState.CANCELLED, cancelled.state());

        int settled = h.service().settleTaskReservations(order.id(), h.ticker.tick());
        assertEquals(1, settled);
        Reservation after = h.ledger.findReservation(loaded.id()).orElseThrow();
        assertEquals(8L, after.confirmedAmount(), "loaded/arrived stock must be confirmed, not released");
        assertEquals(0L, after.releasedAmount());
        assertEquals(0L, after.remaining());
        // A second settle is idempotent and touches nothing.
        assertEquals(0, h.service().settleTaskReservations(order.id(), h.ticker.tick()));
    }

    @Test
    void partiallyLoadedReservationConfirmsArrivedPartAndReleasesTheRest() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        assertTrue(checkStock(h).ok());
        TaskIdRec order = created(h);
        Reservation r = reserve(h, order.id(), 8L);
        h.ledger.markLoaded(r.id(), 3L, h.ticker.tick());

        assertEquals(1, h.service().settleTaskReservations(order.id(), h.ticker.tick()));
        Reservation after = h.ledger.findReservation(r.id()).orElseThrow();
        assertEquals(3L, after.confirmedAmount(), "only the observed/loaded amount is confirmed");
        assertEquals(5L, after.releasedAmount(), "the unconfirmed remainder is released");
        assertEquals(0L, after.remaining());
        assertEquals(0L, after.lostAmount());
    }

    @Test
    void settlementTouchesOnlyReservationsAttributableToTheCancelledTask() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        h.chestPut(0, 1, Step1StorageHarness.STONE, 32);
        assertTrue(checkStock(h).ok());
        TaskIdRec cancelledOrder = created(h);
        TaskIdRec unrelatedOrder = created(h);
        Reservation mine = reserve(h, cancelledOrder.id(), 8L);
        h.ledger.markLoaded(mine.id(), 8L, h.ticker.tick());
        Reservation other = reserve(h, unrelatedOrder.id(), 8L, 1);
        h.ledger.markLoaded(other.id(), 8L, h.ticker.tick());

        assertEquals(1, h.service().settleTaskReservations(cancelledOrder.id(), h.ticker.tick()));
        assertEquals(0L, h.ledger.findReservation(mine.id()).orElseThrow().remaining());
        Reservation untouched = h.ledger.findReservation(other.id()).orElseThrow();
        assertEquals(8L, untouched.remaining(), "another task's reservation must stay held (no double-spend)");
        assertNotNull(untouched.id());
    }

    @Test
    void storageCommandsWaitForActiveCraftOrderAndResumeAfterItEnds() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        assertTrue(checkStock(h).ok());
        TaskIdRec order = created(h);
        TaskOutcome started = h.tasks.apply(order.id(), TaskAction.START,
                h.task(order.id()).revision());
        assertTrue(started.accepted());
        assertEquals(TaskState.READY, started.state());

        assertFalse(h.check().accepted(), "a storage command must not start while an order is active");
        assertEquals(Step1StorageCodes.NOT_READY, h.check().code());

        TaskOutcome ended = h.tasks.apply(order.id(), TaskAction.CANCEL,
                h.task(order.id()).revision());
        assertTrue(ended.accepted());
        assertTrue(h.check().accepted(), "after the order ends, storage commands are accepted again");
    }

    private record CommandResultOk(boolean ok) {
    }

    private static CommandResultOk checkStock(Step1StorageHarness h) {
        com.gtnhrts.rts.api.core.CommandResult result = h.check();
        if (result.accepted()) {
            h.runTask(h.taskId(result), 200);
            TaskView view = h.task(h.taskId(result));
            assertNotNull(view);
            assertTrue(view.state().isTerminal(), "check task must finish: " + view.state());
            assertEquals(TaskState.COMPLETED, view.state());
        }
        return new CommandResultOk(result.accepted());
    }
}
