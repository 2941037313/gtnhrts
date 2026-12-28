package com.gtnhrts.rts.test.autocore.production.queue;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.plan.ProductionQueue;
import com.gtnhrts.rts.api.plan.QueueEntry;
import com.gtnhrts.rts.api.plan.QueueEntryState;
import com.gtnhrts.rts.autocore.production.queue.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class QueueStateMachineTest {

    @Test
    void startMovesQueuedOrWaitingToPlanningAndSetsRunFlags() {
        ProductionQueueModel.State idle = QueueFixtures.state(QueueFixtures.queue("q-1",
                ScopeId.solo("test"), null, List.of(QueueFixtures.entry("a", "test:torch", 2,
                        QueueEntryState.QUEUED, 0)), false, true, 4));
        ProductionQueueModel.Outcome started = QueueEntryStateMachine.startEntry(idle, "a");
        assertTrue(started.accepted() && started.changed());
        assertEquals(QueueEntryState.PLANNING, QueueFixtures.entry(started.state(), "a").state());
        assertEquals("a", started.state().queue().selectedEntryId());
        assertTrue(started.state().queue().running());
        assertFalse(started.state().queue().paused());
        assertEquals(5, started.state().queue().revision());
        assertEquals(ProductionQueueModel.EVENT_PLAN_START_REQUESTED, started.event());

        ProductionQueueModel.State waiting = QueueFixtures.state(QueueFixtures.queue("q-1",
                ScopeId.solo("test"), "a", List.of(QueueFixtures.entry("a", "test:torch", 5,
                        QueueEntryState.WAITING_MANUAL, 0, 3, false, List.of("m"), Map.of())),
                false, true, 8));
        ProductionQueueModel.Outcome confirmed = QueueEntryStateMachine.startEntry(waiting, "a");
        assertTrue(confirmed.accepted() && confirmed.changed());
        QueueEntry confirmedEntry = QueueFixtures.entry(confirmed.state(), "a");
        assertEquals(QueueEntryState.PLANNING, confirmedEntry.state());
        assertEquals(3, confirmedEntry.confirmedDone());
        assertEquals(9, confirmed.state().queue().revision());
        assertTrue(confirmed.state().queue().running());
        assertFalse(confirmed.state().queue().paused());
        assertEquals(ProductionQueueModel.EVENT_PLAN_START_REQUESTED, confirmed.event());
    }

    @Test
    void settingRunningFalseOnlyPausesAndDoesNotInterruptActiveRow() {
        ProductionQueueModel.State active = QueueFixtures.state(QueueFixtures.queue("q-1",
                ScopeId.solo("test"), "a", List.of(QueueFixtures.entry("a", "test:torch", 2,
                        QueueEntryState.PLANNING, 0), QueueFixtures.entry("b", "test:stick", 1,
                        QueueEntryState.QUEUED, 1)), true, false, 3));
        ProductionQueueModel.Outcome paused = QueueEntryStateMachine.setRunning(active, false);
        assertTrue(paused.accepted() && paused.changed());
        assertFalse(paused.state().queue().running());
        assertTrue(paused.state().queue().paused());
        assertEquals(QueueEntryState.PLANNING, QueueFixtures.entry(paused.state(), "a").state());
        assertEquals(QueueEntryState.QUEUED, QueueFixtures.entry(paused.state(), "b").state());
        assertEquals(4, paused.state().queue().revision());
        assertEquals(ProductionQueueModel.EVENT_QUEUE_CHANGED, paused.event());

        ProductionQueueModel.Outcome again = QueueEntryStateMachine.setRunning(paused.state(), false);
        assertTrue(again.accepted());
        assertFalse(again.changed());
        assertEquals(paused.state(), again.state());
        assertEquals(4, again.state().queue().revision());
    }

    @Test
    void completionRequiresExecutingBoundOrderAndEnoughProducedAndIsIdempotent() {
        ProductionQueueModel.State base = QueueFixtures.state(QueueFixtures.queue("q-1",
                ScopeId.solo("test"), "a", List.of(QueueFixtures.entry("a", "test:torch", 5,
                        QueueEntryState.PLANNING, 0), QueueFixtures.entry("b", "test:stick", 1,
                        QueueEntryState.QUEUED, 1)), true, false, 10));
        ProductionQueueModel.Outcome bound = QueueEntryStateMachine.bindOrder(base, "a", "order-1");
        assertTrue(bound.accepted());
        assertFalse(bound.changed());
        assertEquals("order-1", bound.state().orderIdFor("a").orElseThrow());
        ProductionQueueModel.Outcome executing = QueueEntryStateMachine.markExecuting(bound.state(),
                "a", "order-1");
        assertTrue(executing.changed());
        assertEquals(QueueEntryState.EXECUTING, QueueFixtures.entry(executing.state(), "a").state());

        ProductionQueueModel.Outcome progress = QueueEntryStateMachine.onConfirmedProgress(
                executing.state(), "a", "order-1", 2);
        assertTrue(progress.changed());
        assertEquals(2, QueueFixtures.entry(progress.state(), "a").confirmedDone());
        assertEquals(12, progress.state().queue().revision());
        ProductionQueueModel.Outcome repeat = QueueEntryStateMachine.onConfirmedProgress(
                progress.state(), "a", "order-1", 2);
        assertTrue(repeat.accepted());
        assertFalse(repeat.changed());
        assertEquals(progress.state(), repeat.state());
        ProductionQueueModel.Outcome lower = QueueEntryStateMachine.onConfirmedProgress(
                progress.state(), "a", "order-1", 1);
        assertFalse(lower.changed());
        assertEquals(2, QueueFixtures.entry(lower.state(), "a").confirmedDone());

        ProductionQueueModel.Outcome shortDone = QueueEntryStateMachine.onCompleted(
                progress.state(), "a", "order-1", 4);
        assertFalse(shortDone.accepted());
        assertEquals("RTS-EXEC-011", shortDone.code());
        assertEquals(progress.state(), shortDone.state());
        ProductionQueueModel.Outcome wrongOrder = QueueEntryStateMachine.onCompleted(
                progress.state(), "a", "order-old", 5);
        assertFalse(wrongOrder.accepted());
        assertEquals("RTS-EXEC-030", wrongOrder.code());
        assertEquals(progress.state(), wrongOrder.state());

        ProductionQueueModel.Outcome done = QueueEntryStateMachine.onCompleted(
                progress.state(), "a", "order-1", 6);
        assertTrue(done.changed());
        QueueEntry completed = QueueFixtures.entry(done.state(), "a");
        assertEquals(QueueEntryState.COMPLETED, completed.state());
        assertEquals(6, completed.confirmedDone());
        assertNull(done.state().queue().selectedEntryId());
        assertEquals(13, done.state().queue().revision());
        assertEquals(QueueEntryState.QUEUED, QueueFixtures.entry(done.state(), "b").state());
        assertTrue(done.state().orderBindings().isEmpty());

        ProductionQueueModel.Outcome duplicate = QueueEntryStateMachine.onCompleted(
                done.state(), "a", "order-1", 6);
        assertTrue(duplicate.accepted());
        assertFalse(duplicate.changed());
        assertEquals(done.state(), duplicate.state());
        ProductionQueueModel.Outcome terminalProgress = QueueEntryStateMachine.onConfirmedProgress(
                done.state(), "a", "order-wrong", 99);
        assertFalse(terminalProgress.changed());
        assertEquals(done.state(), terminalProgress.state());
    }

    @Test
    void planningFailureKeepsConfirmedProgressAndPausesWithoutAdvancing() {
        ProductionQueueModel.State base = QueueFixtures.state(QueueFixtures.queue("q-1",
                ScopeId.solo("test"), "a", List.of(QueueFixtures.entry("a", "test:torch", 4,
                        QueueEntryState.PLANNING, 0, 2, false, List.of(), Map.of()),
                        QueueFixtures.entry("b", "test:stick", 1, QueueEntryState.QUEUED, 1)),
                true, false, 5));
        ProductionQueueModel.State bound = QueueEntryStateMachine.bindOrder(base, "a", "order-1").state();
        ProductionQueueModel.Outcome waiting = QueueEntryStateMachine.onOrderWaitingManual(bound,
                "a", "order-1", "RTS-PLAN-002");
        assertTrue(waiting.changed());
        QueueEntry a = QueueFixtures.entry(waiting.state(), "a");
        assertEquals(QueueEntryState.WAITING_MANUAL, a.state());
        assertEquals(2, a.confirmedDone());
        assertEquals("a", waiting.state().queue().selectedEntryId());
        assertTrue(waiting.state().queue().paused());
        assertFalse(waiting.state().queue().running());
        assertEquals(6, waiting.state().queue().revision());
        assertEquals(QueueEntryState.QUEUED, QueueFixtures.entry(waiting.state(), "b").state());
        assertTrue(waiting.state().orderBindings().isEmpty());
        assertFalse(QueueAutoAdvance.advanceIfIdle(waiting.state()).changed());
        assertEquals(QueueEntryState.QUEUED, QueueFixtures.entry(
                QueueAutoAdvance.advanceIfIdle(waiting.state()).state(), "b").state());
    }

    @Test
    void failureAndCancellationRemainVisibleAndNeverAdvanceNextRow() {
        ProductionQueueModel.State executing = QueueFixtures.state(QueueFixtures.queue("q-1",
                ScopeId.solo("test"), "a", List.of(QueueFixtures.entry("a", "test:torch", 2,
                        QueueEntryState.PLANNING, 0), QueueFixtures.entry("b", "test:stick", 1,
                        QueueEntryState.QUEUED, 1)), true, false, 3));
        executing = QueueEntryStateMachine.bindOrder(executing, "a", "order-1").state();
        executing = QueueEntryStateMachine.markExecuting(executing, "a", "order-1").state();
        ProductionQueueModel.Outcome failed = QueueEntryStateMachine.onOrderFailed(executing, "a",
                "order-1", "RTS-EXEC-024");
        assertTrue(failed.changed());
        assertEquals(QueueEntryState.FAILED, QueueFixtures.entry(failed.state(), "a").state());
        assertNull(failed.state().queue().selectedEntryId());
        assertTrue(failed.state().queue().paused());
        assertFalse(failed.state().queue().running());
        assertEquals(QueueEntryState.QUEUED, QueueFixtures.entry(failed.state(), "b").state());
        assertFalse(QueueAutoAdvance.advanceIfIdle(failed.state()).changed());
        assertTrue(QueueEntryStateMachine.onOrderFailed(failed.state(), "a", "order-1",
                "late").changed() == false);

        ProductionQueueModel.State fresh = QueueFixtures.state(QueueFixtures.queue("q-1",
                ScopeId.solo("test"), "a", List.of(QueueFixtures.entry("a", "test:torch", 2,
                        QueueEntryState.PLANNING, 0), QueueFixtures.entry("b", "test:stick", 1,
                        QueueEntryState.QUEUED, 1)), true, false, 7));
        fresh = QueueEntryStateMachine.bindOrder(fresh, "a", "order-2").state();
        fresh = QueueEntryStateMachine.markExecuting(fresh, "a", "order-2").state();
        ProductionQueueModel.Outcome cancelled = QueueEntryStateMachine.onOrderCancelled(fresh,
                "a", "order-2", true);
        assertTrue(cancelled.changed());
        assertEquals("cancel_partial", cancelled.reason());
        assertEquals(QueueEntryState.CANCELLED, QueueFixtures.entry(cancelled.state(), "a").state());
        assertNull(cancelled.state().queue().selectedEntryId());
        assertTrue(cancelled.state().queue().paused());
        assertFalse(cancelled.state().queue().running());
        assertEquals(QueueEntryState.QUEUED, QueueFixtures.entry(cancelled.state(), "b").state());
        assertTrue(cancelled.state().orderBindings().isEmpty());
        assertFalse(QueueEntryStateMachine.startEntry(cancelled.state(), "a").accepted());
        assertEquals("RTS-EXEC-030",
                QueueEntryStateMachine.startEntry(cancelled.state(), "a").code());
    }
}

final class QueueFixtures {

    private QueueFixtures() {
    }

    static ProductionQueueModel.State state(ProductionQueue queue) {
        return ProductionQueueModel.state(queue);
    }

    static ProductionQueue queue(String queueId, ScopeId scope, String selected,
            List<QueueEntry> entries, boolean running, boolean paused, long revision) {
        return new ProductionQueue(queueId, scope, selected, entries, running, paused, revision);
    }

    static QueueEntry entry(String id, String target, int count, QueueEntryState state,
            int orderIndex) {
        return entry(id, target, count, state, orderIndex, 0, false, List.of(), Map.of());
    }

    static QueueEntry entry(String id, String target, int count, QueueEntryState state,
            int orderIndex, int confirmedDone, boolean manualTree, List<String> tags,
            Map<String, String> pins) {
        return new QueueEntry(id, target, target.replace("test:", ""), count, tags, manualTree,
                pins, confirmedDone, state, orderIndex);
    }

    static QueueEntry entry(ProductionQueueModel.State state, String id) {
        QueueEntry entry = ProductionQueueModel.entry(state.queue(), id);
        assertNotNull(entry, id);
        return entry;
    }
}
