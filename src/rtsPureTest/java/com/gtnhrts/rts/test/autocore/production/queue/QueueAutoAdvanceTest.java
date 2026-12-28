package com.gtnhrts.rts.test.autocore.production.queue;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.plan.QueueEntry;
import com.gtnhrts.rts.api.plan.QueueEntryState;
import com.gtnhrts.rts.autocore.production.queue.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class QueueAutoAdvanceTest {

    @Test
    void completedCallbackAdvancesToLowestOrderQueuedOnlyWhenRunningUnpaused() {
        ProductionQueueModel.State base = QueueFixtures.state(QueueFixtures.queue("q",
                ScopeId.solo("test"), "a", List.of(
                        QueueFixtures.entry("a", "test:torch", 2, QueueEntryState.PLANNING, 0),
                        QueueFixtures.entry("b", "test:plate", 1, QueueEntryState.QUEUED, 1),
                        QueueFixtures.entry("c", "test:stick", 1, QueueEntryState.QUEUED, 2)),
                true, false, 10));
        ProductionQueueModel.State executing = QueueEntryStateMachine.bindOrder(base, "a", "o1").state();
        executing = QueueEntryStateMachine.markExecuting(executing, "a", "o1").state();
        ProductionQueueModel.Outcome completed = QueueEntryStateMachine.onCompleted(executing, "a",
                "o1", 2);
        assertTrue(completed.changed());
        assertNull(completed.state().queue().selectedEntryId());
        assertEquals(QueueEntryState.QUEUED, QueueFixtures.entry(completed.state(), "b").state());
        ProductionQueueModel.Outcome advanced = QueueAutoAdvance.advanceIfIdle(completed.state());
        assertTrue(advanced.changed());
        assertEquals("b", advanced.state().queue().selectedEntryId());
        assertEquals(QueueEntryState.PLANNING, QueueFixtures.entry(advanced.state(), "b").state());
        assertEquals(QueueEntryState.QUEUED, QueueFixtures.entry(advanced.state(), "c").state());
        assertTrue(advanced.state().queue().running());
        assertFalse(advanced.state().queue().paused());
        assertEquals(ProductionQueueModel.EVENT_PLAN_START_REQUESTED, advanced.event());
        assertEquals(completed.state().queue().revision() + 1,
                advanced.state().queue().revision());
        assertTrue(advanced.state().orderBindings().isEmpty());
    }

    @Test
    void noQueuedSuccessorLeavesNoSelectionAndNoChange() {
        ProductionQueueModel.State state = QueueFixtures.state(QueueFixtures.queue("q",
                ScopeId.solo("test"), null, List.of(
                        QueueFixtures.entry("a", "test:torch", 2, QueueEntryState.COMPLETED, 0)),
                true, false, 5));
        ProductionQueueModel.Outcome outcome = QueueAutoAdvance.advanceIfIdle(state);
        assertTrue(outcome.accepted());
        assertFalse(outcome.changed());
        assertEquals(state, outcome.state());
        assertNull(outcome.state().queue().selectedEntryId());
    }

    @Test
    void pausedStoppedPlanningExecutingOrWaitingRowsBlockAutoAdvance() {
        List<QueueEntry> queued = List.of(QueueFixtures.entry("b", "test:plate", 1,
                QueueEntryState.QUEUED, 1));
        assertBlocked(queue(null, queued, false, false, "b"));
        assertBlocked(queue(null, queued, true, true, "b"));
        List<QueueEntry> withWaiting = List.of(
                QueueFixtures.entry("w", "test:torch", 2, QueueEntryState.WAITING_MANUAL, 0),
                QueueFixtures.entry("b", "test:plate", 1, QueueEntryState.QUEUED, 1));
        assertBlocked(queue("w", withWaiting, true, false, "b"));
        List<QueueEntry> withPlanning = List.of(
                QueueFixtures.entry("p", "test:torch", 2, QueueEntryState.PLANNING, 0),
                QueueFixtures.entry("b", "test:plate", 1, QueueEntryState.QUEUED, 1));
        assertBlocked(queue("p", withPlanning, true, false, "b"));
        List<QueueEntry> withExecuting = List.of(
                QueueFixtures.entry("e", "test:torch", 2, QueueEntryState.EXECUTING, 0),
                QueueFixtures.entry("b", "test:plate", 1, QueueEntryState.QUEUED, 1));
        assertBlocked(queue("e", withExecuting, true, false, "b"));
    }

    @Test
    void failedOrCancelledRowsPauseAndDoNotAutoStartNextQueued() {
        ProductionQueueModel.State base = QueueFixtures.state(QueueFixtures.queue("q",
                ScopeId.solo("test"), "a", List.of(
                        QueueFixtures.entry("a", "test:torch", 2, QueueEntryState.PLANNING, 0),
                        QueueFixtures.entry("b", "test:plate", 1, QueueEntryState.QUEUED, 1)),
                true, false, 2));
        ProductionQueueModel.State bound = QueueEntryStateMachine.bindOrder(base, "a", "o2").state();
        ProductionQueueModel.Outcome failed = QueueEntryStateMachine.onOrderFailed(bound, "a", "o2",
                "RTS-EXEC-024");
        assertTrue(failed.changed());
        assertFalse(failed.state().queue().running());
        assertTrue(failed.state().queue().paused());
        assertFalse(QueueAutoAdvance.advanceIfIdle(failed.state()).changed());
        assertEquals(QueueEntryState.QUEUED, QueueFixtures.entry(
                QueueAutoAdvance.advanceIfIdle(failed.state()).state(), "b").state());

        ProductionQueueModel.Outcome cancelled = QueueEntryStateMachine.onOrderCancelled(bound,
                "a", "o2", false);
        assertTrue(cancelled.changed());
        assertFalse(cancelled.state().queue().running());
        assertTrue(cancelled.state().queue().paused());
        assertFalse(QueueAutoAdvance.advanceIfIdle(cancelled.state()).changed());
        assertEquals(QueueEntryState.QUEUED, QueueFixtures.entry(
                QueueAutoAdvance.advanceIfIdle(cancelled.state()).state(), "b").state());
    }

    @Test
    void removingManualBlockerDoesNotResumeUntilExplicitRunningOrStart() {
        ProductionQueueModel.State blocked = QueueFixtures.state(QueueFixtures.queue("q",
                ScopeId.solo("test"), "w", List.of(
                        QueueFixtures.entry("w", "test:torch", 2, QueueEntryState.WAITING_MANUAL, 0),
                        QueueFixtures.entry("b", "test:plate", 1, QueueEntryState.QUEUED, 1)),
                false, true, 6));
        ProductionQueueModel.Outcome removed = QueueEntryStateMachine.removeEntry(blocked, "w");
        assertTrue(removed.changed());
        assertNull(removed.state().queue().selectedEntryId());
        assertEquals(QueueEntryState.QUEUED, QueueFixtures.entry(removed.state(), "b").state());
        assertFalse(QueueAutoAdvance.advanceIfIdle(removed.state()).changed());

        ProductionQueueModel.Outcome running = QueueEntryStateMachine.setRunning(removed.state(), true);
        assertTrue(running.changed());
        assertTrue(running.state().queue().running());
        assertFalse(running.state().queue().paused());
        assertEquals(QueueEntryState.QUEUED, QueueFixtures.entry(running.state(), "b").state());
        ProductionQueueModel.Outcome advanced = QueueAutoAdvance.advanceIfIdle(running.state());
        assertTrue(advanced.changed());
        assertEquals(QueueEntryState.PLANNING, QueueFixtures.entry(advanced.state(), "b").state());
        assertEquals("b", advanced.state().queue().selectedEntryId());

        ProductionQueueModel.Outcome explicit = QueueEntryStateMachine.startEntry(blocked, "w");
        assertTrue(explicit.changed());
        assertEquals(QueueEntryState.PLANNING, QueueFixtures.entry(explicit.state(), "w").state());
        assertTrue(explicit.state().queue().running());
        assertFalse(explicit.state().queue().paused());
        assertEquals("w", explicit.state().queue().selectedEntryId());
        assertEquals(QueueEntryState.QUEUED, QueueFixtures.entry(explicit.state(), "b").state());
    }

    private static ProductionQueueModel.State queue(String selected, List<QueueEntry> entries,
            boolean running, boolean paused, String ignored) {
        return QueueFixtures.state(QueueFixtures.queue("q", ScopeId.solo("test"), selected, entries,
                running, paused, 3));
    }

    private static void assertBlocked(ProductionQueueModel.State state) {
        ProductionQueueModel.Outcome outcome = QueueAutoAdvance.advanceIfIdle(state);
        assertTrue(outcome.accepted());
        assertFalse(outcome.changed());
        assertEquals(state, outcome.state());
        assertEquals(QueueEntryState.QUEUED, QueueFixtures.entry(outcome.state(), "b").state());
    }
}
