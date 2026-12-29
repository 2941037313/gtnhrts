package com.gtnhrts.rts.step1.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.automation.step1.contract.Step1OrderIntake;
import com.gtnhrts.rts.automation.step1.order.OrderCodes;
import com.gtnhrts.rts.automation.step1.order.OrderQueueAction;
import com.gtnhrts.rts.automation.step1.order.OrderQueueResult;
import com.gtnhrts.rts.automation.step1.order.OrderQueueRuntime;
import com.gtnhrts.rts.automation.step1.order.OrderQueueView;
import static com.gtnhrts.rts.step1.order.OrderFakes.COBBLE;
import static com.gtnhrts.rts.step1.order.OrderFakes.FURNACE;
import com.gtnhrts.rts.step1.order.OrderTestSupport.Harness;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** S05 queue semantics: pause/resume/cancel, one active order, no auto-wake, recovery, world exit. */
final class OrderQueueSemanticsTest {

    private static final int MAX_TICKS = 500;

    private static void awaitState(Harness h, String taskId, TaskState wanted, int maxTicks) {
        int used = h.runUntil(() -> h.stateOf(taskId).equals(wanted.name()), maxTicks);
        assertTrue(used >= 0, "order " + taskId + " did not reach " + wanted + " (state="
                + h.stateOf(taskId) + ", failure=" + failureOf(h, taskId) + ", view=" + h.view() + ")");
    }

    private static void awaitCondition(Harness h, java.util.function.BooleanSupplier condition,
            int maxTicks, String message) {
        int used = h.runUntil(condition, maxTicks);
        assertTrue(used >= 0, message + " (state=" + h.view() + ")");
    }

    private static String failureOf(Harness h, String taskId) {
        com.gtnhrts.rts.api.core.TaskView view = h.task(taskId);
        return view == null || view.failure() == null ? "" : view.failure().code() + "/"
                + view.failure().messageKey() + view.failure().args();
    }

    private static int totalCobble(Harness h) {
        return h.chestCount(COBBLE) + h.playerCount(COBBLE) + h.workbench.gridCount(COBBLE)
                + h.workbench.cursorCount();
    }

    @Test
    void pauseDuringWorkbenchDrainsToSafeCheckpointThenNextOrderStartsAndResumeNeverPreempts() {
        Harness h = new Harness();
        h.seedChestCobble(16);
        String a = h.order("plan-a", 1);
        String b = h.order("plan-b", 1);

        awaitCondition(h, () -> h.workbench.gridStackCount() >= 3, 200, "A should be mid-placement");
        assertEquals("DRAFT", h.stateOf(b), "B waits while A is active");
        assertEquals("RUNNING", h.stateOf(a));

        OrderQueueResult pause = h.action(a, OrderQueueAction.PAUSE);
        assertTrue(pause.accepted(), "pause accepted");
        assertTrue(pause.deferred(), "pause with open workbench is deferred until the scene is safe");
        assertEquals("RUNNING", h.stateOf(a), "A keeps the lease while draining");
        assertTrue(h.entry(a).pauseRequested(), "queue view exposes the deferred pause");
        assertTrue(h.entry(a).pausing());

        int guard = 0;
        while (!h.stateOf(a).equals("PAUSED") && guard++ < 120) {
            h.tick();
            assertEquals(0, h.playerCount(FURNACE), "pause drain must not complete a craft");
            assertNotEquals("RUNNING", h.stateOf(b), "B must not start before A is safely paused");
            if (!h.stateOf(a).equals("PAUSED")) {
                assertEquals(16, totalCobble(h), "cobblestone stays conserved during drain");
            }
        }
        assertEquals("PAUSED", h.stateOf(a), "A drained to a safe checkpoint and paused");
        assertEquals(0, h.workbench.gridStackCount(), "grid unwound before pausing");
        assertEquals(0, h.workbench.cursorCount(), "cursor empty before pausing");
        assertEquals(0, h.workbench.gridCount(COBBLE));
        assertEquals("CLOSED", h.workbench.state().name(), "workbench closed before pausing");
        assertFalse(h.entry(a).pauseRequested(), "pause request cleared after PAUSED applied");
        assertEquals(16, totalCobble(h), "all cobblestone conserved after pause drain");

        // B auto-starts once A is paused; A stays paused.
        awaitState(h, b, TaskState.COMPLETED, MAX_TICKS);
        assertEquals("PAUSED", h.stateOf(a), "A is not auto-woken by B completing");
        assertEquals(1, h.playerCount(FURNACE), "B produced one furnace");
        assertFalse(h.entry(a).resumePending());
        h.run(6);
        assertEquals("PAUSED", h.stateOf(a), "paused order stays paused while the queue is idle");

        // Explicit continue: no active order -> immediate RESUME -> A finishes from its checkpoint.
        OrderQueueResult resume = h.action(a, OrderQueueAction.RESUME);
        assertTrue(resume.accepted());
        assertFalse(resume.resumePending());
        assertFalse(resume.deferred());
        awaitState(h, a, TaskState.COMPLETED, MAX_TICKS);

        assertEquals(2, h.playerCount(FURNACE), "both orders completed exactly once each");
        assertEquals(0, h.chestCount(COBBLE));
        assertEquals(0, h.playerCount(COBBLE));
        assertEquals(0, h.workbench.gridStackCount());
        assertEquals(0, h.workbench.cursorCount());
        assertEquals("CLOSED", h.workbench.state().name());
    }

    @Test
    void explicitResumeWhileAnotherOrderIsActiveOnlyRecordsResumePending() {
        Harness h = new Harness();
        h.seedChestCobble(16);
        String a = h.order("plan-a", 1);
        String b = h.order("plan-b", 1);

        // Pause A before any window opens: immediate PAUSED.
        awaitCondition(h, () -> h.stateOf(a).equals("RUNNING") && h.nav.starts >= 1, 40,
                "A should be walking");
        OrderQueueResult pause = h.action(a, OrderQueueAction.PAUSE);
        assertTrue(pause.accepted());
        assertFalse(pause.deferred(), "no workbench window -> immediate PAUSED");
        assertEquals("PAUSED", h.stateOf(a));
        assertFalse(h.entry(a).resumePending());

        // B auto-starts. Request continue for A while B is active.
        awaitCondition(h, () -> h.stateOf(b).equals("RUNNING"), 40, "B auto-starts when A pauses");
        OrderQueueResult resume = h.action(a, OrderQueueAction.RESUME);
        assertTrue(resume.accepted(), "continue request accepted");
        assertTrue(resume.resumePending(), "continue is remembered");
        assertTrue(resume.deferred(), "continue waits for the active order");
        assertEquals("PAUSED", h.stateOf(a), "A remains PAUSED while B is active");
        assertTrue(h.entry(a).resumePending());
        assertTrue(h.entry(a).resumeRequested());
        assertNotEquals("RUNNING", h.stateOf(a));

        List<String> timeline = new ArrayList<>();
        int guard = 0;
        while (!h.stateOf(a).equals("COMPLETED") && guard++ < MAX_TICKS) {
            h.tick();
            TaskState bs = h.task(b).state();
            assertFalse(bs == TaskState.RUNNING && h.task(a).state() == TaskState.RUNNING,
                    "A must never run concurrently with B");
            timeline.add(h.task(a).state() + "/" + h.task(b).state());
        }
        assertEquals("COMPLETED", h.stateOf(a), "A resumed automatically after B completed");
        assertEquals("COMPLETED", h.stateOf(b));
        assertEquals(2, h.playerCount(FURNACE));
        assertEquals(0, h.chestCount(COBBLE));
        assertEquals(0, h.playerCount(COBBLE));
        // A only started after B's completion: first RUNNING entry for A follows B COMPLETED.
        int bDone = -1;
        int aRestart = -1;
        for (int i = 0; i < timeline.size(); i++) {
            String[] parts = timeline.get(i).split("/");
            if (bDone < 0 && parts[1].equals("COMPLETED")) bDone = i;
            if (aRestart < 0 && parts[0].equals("RUNNING")) aRestart = i;
        }
        assertTrue(bDone >= 0 && aRestart > bDone, "A did not preempt B");
        assertFalse(h.entry(a).resumePending(), "continue request cleared once A resumed");
    }

    @Test
    void schedulerPauseWithOpenWorkbenchSafensBeforeNextOrderAndNeverAutoWakes() {
        Harness h = new Harness();
        h.seedChestCobble(16);
        String a = h.order("plan-a", 1);
        String b = h.order("plan-b", 1);
        awaitCondition(h, () -> h.workbench.gridStackCount() >= 3, 200, "A should be mid-placement");

        // Global P pause (PlayerControl.USER_PAUSE): the scheduler pauses the active order and calls
        // onPause; the driver sends no further click while control is PAUSED.
        h.control.requestPause(PlayerControl.Reason.USER_PAUSE, h.tick + 1);
        int clicksBefore = h.totalClicks();
        h.tick();
        assertEquals("PAUSED", h.stateOf(a), "scheduler pause marks the active order PAUSED");
        assertEquals(clicksBefore, h.totalClicks(), "no click after the P pause");

        // While control is PAUSED nothing runs and the open workbench scene is left untouched.
        h.run(5);
        assertEquals("PAUSED", h.stateOf(a));
        assertEquals("DRAFT", h.stateOf(b));
        assertEquals(clicksBefore, h.totalClicks(), "no automated click while control is PAUSED");
        assertEquals("CONFIRMED", h.workbench.state().name(), "window kept until control is AUTO again");
        assertTrue(h.workbench.gridStackCount() >= 3, "scene preserved while paused");
        assertFalse(h.entry(a).resumePending());

        // P resumes AUTO: the coordinator drains A's window to a safe checkpoint (temporary auto
        // lease) before promoting B; A stays PAUSED and is not auto-woken by B completing.
        h.control.requestResume(h.tick + 1);
        awaitState(h, b, TaskState.COMPLETED, MAX_TICKS + 150);
        assertEquals("PAUSED", h.stateOf(a), "P resume does not auto-wake the paused order");
        assertEquals(0, h.workbench.gridStackCount(), "A's grid unwound before B started");
        assertEquals(0, h.workbench.cursorCount(), "A's cursor emptied before B started");
        assertEquals("CLOSED", h.workbench.state().name(), "A's window closed safely");
        assertEquals(1, h.playerCount(FURNACE), "only B crafted so far");
        assertEquals(16, totalCobble(h) + 8 * h.playerCount(FURNACE), "cobblestone conserved");
        assertFalse(h.entry(a).resumePending());

        // Explicit continue for A completes it from the safe checkpoint.
        assertTrue(h.action(a, OrderQueueAction.RESUME).accepted());
        awaitState(h, a, TaskState.COMPLETED, MAX_TICKS);
        assertEquals(2, h.playerCount(FURNACE));
        assertEquals(0, h.chestCount(COBBLE));
        assertEquals(0, h.playerCount(COBBLE));
        assertEquals(0, h.workbench.gridStackCount());
        assertEquals(0, h.workbench.cursorCount());
        assertEquals("CLOSED", h.workbench.state().name());
    }

    @Test
    void pausedOrderIsNotAutoWokenByIdleQueueOrNewOrderAndPauseClearsPendingResume() {
        Harness h = new Harness();
        h.seedChestCobble(24);
        String a = h.order("plan-a", 1);
        awaitCondition(h, () -> h.workbench.gridStackCount() >= 2, 200, "A should be mid-placement");
        assertTrue(h.action(a, OrderQueueAction.PAUSE).accepted());
        awaitState(h, a, TaskState.PAUSED, 120);

        int clicksAtPause = h.totalClicks();
        h.run(15);
        assertEquals("PAUSED", h.stateOf(a), "idle queue never wakes a paused order");
        assertEquals(clicksAtPause, h.totalClicks(), "no clicks while paused");
        assertEquals(0, h.playerCount(FURNACE), "no craft happens for a paused order");
        assertFalse(h.entry(a).resumePending());

        // A new order joins; it starts and completes; A stays paused without a continue request.
        String b = h.order("plan-b", 1);
        awaitState(h, b, TaskState.COMPLETED, MAX_TICKS);
        assertEquals("PAUSED", h.stateOf(a), "new order and its completion do not wake a paused order");
        assertFalse(h.entry(a).resumePending());
        assertEquals(1, h.playerCount(FURNACE));

        // Continue A; request continue while idle -> immediate resume. Then pause clears a queued
        // continue request when another order is active.
        String c = h.order("plan-c", 1);
        awaitCondition(h, () -> h.stateOf(c).equals("RUNNING"), 40, "C should run");
        OrderQueueResult resume = h.action(a, OrderQueueAction.RESUME);
        assertTrue(resume.accepted());
        assertTrue(resume.resumePending());
        assertEquals("PAUSED", h.stateOf(a));
        OrderQueueResult pauseAgain = h.action(a, OrderQueueAction.PAUSE);
        assertTrue(pauseAgain.accepted());
        assertFalse(pauseAgain.resumePending(), "pause clears a pending continue request");
        assertFalse(h.entry(a).resumePending());
        awaitState(h, c, TaskState.COMPLETED, MAX_TICKS);
        h.run(8);
        assertEquals("PAUSED", h.stateOf(a), "cleared continue request never auto-wakes A");
        assertEquals(2, h.playerCount(FURNACE), "B and C completed; A still paused");

        // Explicit resume finally completes A from its checkpoint: the third furnace is crafted
        // and every cobblestone is accounted for (24 = 3 crafts x 8).
        assertTrue(h.action(a, OrderQueueAction.RESUME).accepted());
        awaitState(h, a, TaskState.COMPLETED, MAX_TICKS);
        assertEquals(3, h.playerCount(FURNACE), "three orders, three furnaces");
        assertEquals(0, h.chestCount(COBBLE));
        assertEquals(0, h.playerCount(COBBLE));
        assertEquals(0, h.workbench.gridStackCount());
        assertEquals(0, h.workbench.cursorCount());
        assertEquals("CLOSED", h.workbench.state().name());
    }

    @Test
    void cancelWaitingOrderDoesNotAffectActiveOrOtherOrders() {
        Harness h = new Harness();
        h.seedChestCobble(24);
        String a = h.order("plan-a", 1);
        String b = h.order("plan-b", 1);
        String c = h.order("plan-c", 1);
        awaitCondition(h, () -> h.stateOf(a).equals("RUNNING"), 20, "A should start");
        h.run(4);

        OrderQueueResult cancelled = h.action(c, OrderQueueAction.CANCEL);
        assertTrue(cancelled.accepted());
        assertEquals("CANCELLED", h.stateOf(c), "waiting C cancels immediately");
        assertFalse(cancelled.deferred());
        assertEquals("RUNNING", h.stateOf(a), "A is unaffected by cancelling C");
        assertEquals("DRAFT", h.stateOf(b), "B stays queued");
        assertFalse(h.entry(c).canCancel());
        assertTrue(h.entry(c).canPause() == false);

        awaitState(h, a, TaskState.COMPLETED, MAX_TICKS);
        awaitState(h, b, TaskState.COMPLETED, MAX_TICKS);
        assertEquals("CANCELLED", h.stateOf(c), "C never ran");
        assertEquals(2, h.playerCount(FURNACE));
        assertEquals(8, h.chestCount(COBBLE));
        assertEquals(0, h.playerCount(COBBLE));
        assertEquals(2, h.totalFetches(), "only A and B fetched");
        assertTrue(h.view().activeTaskId().isEmpty());
        assertFalse(h.view().blocked());
    }

    @Test
    void cancelActiveOrderDuringWorkbenchDrainsUnwindsAndCancels() {
        Harness h = new Harness();
        h.seedChestCobble(8);
        String a = h.order("plan-a", 1);
        awaitCondition(h, () -> h.workbench.gridStackCount() >= 2, 200, "A should be mid-placement");

        OrderQueueResult cancel = h.action(a, OrderQueueAction.CANCEL);
        assertTrue(cancel.accepted());
        assertTrue(cancel.deferred(), "cancel with open workbench drains first");
        assertEquals("RUNNING", h.stateOf(a));
        assertTrue(h.entry(a).cancelRequested());
        assertTrue(h.entry(a).cancelling());

        awaitState(h, a, TaskState.CANCELLED, 120);
        assertEquals(0, h.workbench.gridStackCount(), "grid unwound on cancel");
        assertEquals(0, h.workbench.cursorCount(), "cursor empty on cancel");
        assertEquals("CLOSED", h.workbench.state().name(), "window closed on cancel");
        assertEquals(8, h.playerCount(COBBLE), "fetched materials returned to the player inventory");
        assertEquals(0, h.chestCount(COBBLE));
        assertEquals(0, h.playerCount(FURNACE), "cancel never crafts");
        assertFalse(h.entry(a).cancelRequested());
        assertFalse(h.entry(a).parked());
        assertFalse(h.view().blocked(), "cancelled order no longer blocks the queue");

        // A new order can run afterwards and uses the materials left in the player inventory.
        String b = h.order("plan-b", 1);
        awaitState(h, b, TaskState.COMPLETED, MAX_TICKS);
        assertEquals(1, h.playerCount(FURNACE));
        assertEquals(0, h.chestCount(COBBLE));
        assertEquals(0, h.playerCount(COBBLE));
    }

    @Test
    void duplicateIntakeWithSamePlanIdReturnsSameTaskAndCreatesOneOrder() {
        Harness h = new Harness();
        h.seedChestCobble(8);
        Step1OrderIntake.Result first = h.intake("plan-dup", 1);
        Step1OrderIntake.Result second = h.intake("plan-dup", 1);
        assertTrue(first.accepted());
        assertTrue(second.accepted());
        assertEquals(first.taskId(), second.taskId(), "same planId is idempotent");
        assertEquals(1, h.rootChildren(), "only one task is created");
        assertEquals(1, h.entries().size());

        awaitState(h, first.taskId(), TaskState.COMPLETED, MAX_TICKS);
        Step1OrderIntake.Result third = h.intake("plan-dup", 1);
        assertTrue(third.accepted());
        assertEquals(first.taskId(), third.taskId(), "retry after completion still returns the order");
        assertEquals(1, h.rootChildren());
        assertEquals(1, h.playerCount(FURNACE));
        assertEquals(0, h.chestCount(COBBLE));
    }

    @Test
    void worldReentryTurnsNonTerminalOrderRecoveringOnlyCancelUnblocksNewOrders() {
        Harness h1 = new Harness();
        h1.seedChestCobble(8);
        String legacy = h1.order("plan-legacy", 1);
        awaitCondition(h1, () -> h1.workbench.gridStackCount() >= 2, 200,
                "legacy order should be mid-craft");
        assertEquals("RUNNING", h1.stateOf(legacy));

        // World exit: in-memory run/evidence/resume state is dropped; task records are untouched.
        h1.orders.shutdown("world_exit");
        assertTrue(h1.orders.isShutdown());
        assertTrue(h1.orders.evidence(legacy).isEmpty(), "world-scoped evidence cleared on exit");
        assertTrue(h1.orders.action(h1.tick, legacy, OrderQueueAction.PAUSE).accepted() == false,
                "shut-down runtime rejects actions");
        assertEquals("RUNNING", h1.stateOf(legacy), "shutdown itself never mutates task records");

        // Re-enter the world: TaskRuntime turns non-terminal tasks into RECOVERING.
        Harness h2 = new Harness(h1.store, 100L);
        h2.seedChestCobble(8);
        h2.tick();
        assertEquals("RECOVERING", h2.stateOf(legacy), "non-terminal order becomes RECOVERING on load");
        OrderQueueView view = h2.view();
        assertTrue(view.recovering());
        assertTrue(view.blocked());
        assertEquals(OrderQueueRuntime.BLOCK_RECOVERING, view.blockReason());
        OrderQueueView.Entry entry = h2.entry(legacy);
        assertTrue(entry.recovering());
        assertTrue(entry.needsReview());
        assertFalse(entry.canResume(), "RECOVERING offers no continue");
        assertTrue(entry.canCancel(), "RECOVERING can only be reconciled/cancelled");

        // A new order is refused while the legacy RECOVERING order exists.
        Step1OrderIntake.Result refused = h2.intake("plan-new", 1);
        assertFalse(refused.accepted());
        assertEquals(OrderCodes.CODE_INTAKE_RECOVERING, refused.code());
        assertEquals(1, h2.rootChildren());
        // Explicit resume of a RECOVERING order is refused.
        OrderQueueResult resume = h2.action(legacy, OrderQueueAction.RESUME);
        assertFalse(resume.accepted());
        assertEquals(OrderCodes.CODE_RECOVERING_BLOCKS, resume.code());

        // Ticking never executes or converts the RECOVERING order; nothing is clicked/opened.
        h2.run(20);
        assertEquals("RECOVERING", h2.stateOf(legacy), "RECOVERING is never started or auto-converted");
        assertEquals(0, h2.totalOpens(), "no workbench opened for RECOVERING order");
        assertEquals(0, h2.totalClicks(), "no click replayed for RECOVERING order");
        assertEquals(0, h2.totalFetches(), "no fetch replayed for RECOVERING order");
        assertEquals(8, h2.chestCount(COBBLE));

        // Reconcile and cancel -> queue unblocks -> new order accepted and completes.
        OrderQueueResult cancel = h2.action(legacy, OrderQueueAction.CANCEL);
        assertTrue(cancel.accepted());
        assertFalse(cancel.deferred());
        assertEquals("CANCELLED", h2.stateOf(legacy));
        assertFalse(h2.view().recovering());
        h2.tick();
        assertFalse(h2.view().blocked());
        Step1OrderIntake.Result accepted = h2.intake("plan-new2", 1);
        assertTrue(accepted.accepted());
        awaitState(h2, accepted.taskId(), TaskState.COMPLETED, MAX_TICKS);
        assertEquals(1, h2.playerCount(FURNACE));
        assertEquals(0, h2.chestCount(COBBLE));
        assertEquals("CANCELLED", h2.stateOf(legacy));
    }

    @Test
    void acknowledgeMovesNeedsAttentionToPausedAndResumeRevalidates() {
        Harness h = new Harness();
        h.seedChestCobble(8);
        h.fetch.forcedOutcome = com.gtnhrts.rts.api.core.InstructionStatus.UNCERTAIN;
        String taskId = h.order("plan-uncertain-fetch", 1);
        awaitState(h, taskId, TaskState.NEEDS_ATTENTION, MAX_TICKS);

        OrderQueueView.Entry entry = h.entry(taskId);
        assertTrue(entry.canAcknowledge());
        assertFalse(entry.canResume(), "NEEDS_ATTENTION cannot be resumed directly");
        OrderQueueResult resume = h.action(taskId, OrderQueueAction.RESUME);
        assertFalse(resume.accepted(), "direct resume of NEEDS_ATTENTION is refused");
        assertEquals("NEEDS_ATTENTION", h.stateOf(taskId));

        // The uncertain fetch is never replayed; acknowledge -> paused, then explicit resume.
        h.run(10);
        assertEquals(1, h.totalFetches(), "uncertain fetch instruction is never replayed");
        assertEquals(0, h.totalOpens());
        assertTrue(h.action(taskId, OrderQueueAction.ACKNOWLEDGE).accepted());
        assertEquals("PAUSED", h.stateOf(taskId));

        // Re-observe: the fetch is allowed to run again only after an explicit resume; the new
        // attempt succeeds and the order completes.
        h.fetch.forcedOutcome = com.gtnhrts.rts.api.core.InstructionStatus.COMPLETED;
        OrderQueueResult resumed = h.action(taskId, OrderQueueAction.RESUME);
        assertTrue(resumed.accepted());
        awaitState(h, taskId, TaskState.COMPLETED, MAX_TICKS);
        assertEquals(2, h.totalFetches(), "a fresh fetch instruction was issued after re-validation");
        assertTrue(h.fetch.requests.get(1).flowId().endsWith(":2"), "second fetch round uses a new flow id");
        assertEquals(1, h.playerCount(FURNACE));
        assertEquals(0, h.chestCount(COBBLE));
        assertEquals(0, h.playerCount(COBBLE));
    }
}
