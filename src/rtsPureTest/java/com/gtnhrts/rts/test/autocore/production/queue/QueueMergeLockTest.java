package com.gtnhrts.rts.test.autocore.production.queue;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.plan.QueueEntry;
import com.gtnhrts.rts.api.plan.QueueEntryState;
import com.gtnhrts.rts.autocore.production.queue.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class QueueMergeLockTest {

    @Test
    void idleUnpinnedThreePlusTwoMergesIntoOneRowPreservingIdentityAndTags() {
        ProductionQueueModel.State idle = queue(5, List.of(
                QueueFixtures.entry("a", "test:torch", 3, QueueEntryState.QUEUED, 0, 0, false,
                        List.of("alpha"), Map.of()),
                QueueFixtures.entry("b", "test:plate", 1, QueueEntryState.QUEUED, 1)));
        QueueMergePolicy.EnqueuePlan plan = QueueMergePolicy.enqueue(idle, "incoming", "test:torch",
                "Torch", 2, List.of("beta", "alpha"), false, Map.of(), false);
        assertTrue(plan.accepted());
        assertNull(plan.code());
        assertEquals("a", plan.entry().entryId());
        assertEquals(5, plan.entry().count());
        assertEquals(0, plan.entry().orderIndex());
        assertEquals(List.of("alpha", "beta"), plan.entry().tags());
        var queue = plan.state().queue();
        assertEquals(2, queue.entries().size());
        assertEquals(6, queue.revision());
        assertEquals(List.of("a", "b"), queue.entries().stream().map(QueueEntry::entryId).toList());
        assertEquals(5, queue.entries().get(0).count());
        assertEquals(1, queue.entries().get(1).count());
    }

    @Test
    void mergeSkipsManualPinnedWaitingActiveAndOtherTargetRows() {
        List<QueueEntry> entries = new ArrayList<>();
        entries.add(QueueFixtures.entry("w", "test:torch", 2, QueueEntryState.WAITING_MANUAL, 0));
        entries.add(QueueFixtures.entry("c", "test:torch", 2, QueueEntryState.COMPLETED, 1));
        entries.add(QueueFixtures.entry("m", "test:torch", 2, QueueEntryState.QUEUED, 2, 0, true,
                List.of(), Map.of()));
        entries.add(QueueFixtures.entry("p", "test:torch", 2, QueueEntryState.QUEUED, 3, 0, false,
                List.of(), Map.of("test:ore", "test:ingot")));
        entries.add(QueueFixtures.entry("other", "test:plate", 2, QueueEntryState.QUEUED, 4));
        entries.add(QueueFixtures.entry("eligible", "test:torch", 3, QueueEntryState.QUEUED, 5));
        ProductionQueueModel.State state = QueueFixtures.state(QueueFixtures.queue("q", ScopeId.solo("test"),
                null, entries, false, true, 1));
        QueueMergePolicy.EnqueuePlan merged = QueueMergePolicy.enqueue(state, "new", "test:torch",
                "Torch", 2, List.of("x"), false, Map.of(), false);
        assertTrue(merged.accepted());
        assertEquals("eligible", merged.entry().entryId());
        assertEquals(6, merged.state().queue().entries().size());
        // no-op unsupported merge into protected rows: every protected row keeps its count
        assertEquals(2, QueueFixtures.entry(merged.state(), "w").count());
        assertEquals(2, QueueFixtures.entry(merged.state(), "m").count());
        assertEquals(2, QueueFixtures.entry(merged.state(), "p").count());
        assertEquals(2, QueueFixtures.entry(merged.state(), "other").count());
        assertEquals(5, QueueFixtures.entry(merged.state(), "eligible").count());

        LinkedHashMap<String, String> pins = new LinkedHashMap<>();
        pins.put("test:torch", "test:stick");
        pins.put("test:coal", "test:charcoal");
        QueueMergePolicy.EnqueuePlan pinned = QueueMergePolicy.enqueue(state, "new-pin",
                "test:torch", "Torch", 4, List.of("pinned"), false, pins, false);
        assertTrue(pinned.accepted());
        assertEquals("new-pin", pinned.entry().entryId());
        assertEquals(7, pinned.state().queue().entries().size());
        // QueueEntry uses Map.copyOf, whose iteration order is deliberately unspecified.
        assertEquals(java.util.Set.of("test:coal", "test:torch"), new java.util.HashSet<>(pinned.entry().pins().keySet()));
        assertEquals(List.of("test:coal", "test:torch"), new ArrayList<>(QueueMergePolicy.canonicalPins(pins).keySet()));
        assertEquals(6, pinned.entry().orderIndex());
        assertTrue(pinned.entry().pins().containsValue("test:charcoal"));
        assertEquals("w", pinned.state().queue().entries().get(0).entryId());
    }

    @Test
    void pinnedFlagManualTreeAndAnyNonEmptyPinsForceNewRowWithoutMerge() {
        ProductionQueueModel.State idle = QueueFixtures.state(QueueFixtures.queue("q",
                ScopeId.solo("test"), null, List.of(QueueFixtures.entry("a", "test:torch", 3,
                        QueueEntryState.QUEUED, 0)), false, true, 0));
        QueueMergePolicy.EnqueuePlan pinnedFlag = QueueMergePolicy.enqueue(idle, "p1", "test:torch",
                "Torch", 1, List.of(), false, Map.of(), true);
        assertTrue(pinnedFlag.accepted());
        assertEquals("p1", pinnedFlag.entry().entryId());
        assertEquals(2, pinnedFlag.state().queue().entries().size());
        assertEquals(3, QueueFixtures.entry(pinnedFlag.state(), "a").count());

        QueueMergePolicy.EnqueuePlan manual = QueueMergePolicy.enqueue(idle, "p2", "test:torch",
                "Torch", 1, List.of(), true, Map.of(), false);
        assertEquals("p2", manual.entry().entryId());
        assertTrue(manual.entry().manualTree());
        assertEquals(2, manual.state().queue().entries().size());

        QueueMergePolicy.EnqueuePlan pinnedMap = QueueMergePolicy.enqueue(idle, "p3",
                "test:torch", "Torch", 1, List.of(), false, Map.of("test:ore", "test:ingot"), false);
        assertEquals("p3", pinnedMap.entry().entryId());
        assertEquals(2, pinnedMap.state().queue().entries().size());
        assertEquals(3, QueueFixtures.entry(pinnedMap.state(), "a").count());
        assertEquals(1, pinnedMap.state().queue().revision());
    }

    @Test
    void invalidInputsAndCountOverflowRejectWith030AndNoSideEffects() {
        ProductionQueueModel.State state = QueueFixtures.state(QueueFixtures.queue("q",
                ScopeId.solo("test"), null, List.of(QueueFixtures.entry("a", "test:torch",
                        Integer.MAX_VALUE, QueueEntryState.QUEUED, 0)), false, true, 2));
        assertRejected(QueueMergePolicy.enqueue(state, "x", "", "T", 1, List.of(), false, Map.of(),
                false), state);
        assertRejected(QueueMergePolicy.enqueue(state, "x", "test:torch", "T", 0, List.of(), false,
                Map.of(), false), state);
        assertRejected(QueueMergePolicy.enqueue(state, "x", "test:torch", "T", 1, List.of(), false,
                Map.of(" ", "v"), false), state);
        assertRejected(QueueMergePolicy.enqueue(state, "x", "test:torch", "T", 1, List.of(), false,
                Map.of("k", " "), false), state);
        assertRejected(QueueMergePolicy.enqueue(state, " ", "test:torch", "T", 1, List.of(), false,
                Map.of(), false), state);
        QueueMergePolicy.EnqueuePlan overflow = QueueMergePolicy.enqueue(state, "x",
                "test:torch", "T", 1, List.of(), false, Map.of(), false);
        assertFalse(overflow.accepted());
        assertEquals("count_overflow", overflow.reason());
        assertEquals("RTS-EXEC-030", overflow.code());
        assertEquals(state, overflow.state());
        assertEquals(2, overflow.state().queue().revision());
    }

    @Test
    void activeRowsLockCountRemoveStartWhileQueuedRowsStayMutable() {
        ProductionQueueModel.State planning = QueueFixtures.state(QueueFixtures.queue("q",
                ScopeId.solo("test"), "a", List.of(
                        QueueFixtures.entry("a", "test:torch", 3, QueueEntryState.PLANNING, 0),
                        QueueFixtures.entry("b", "test:plate", 4, QueueEntryState.QUEUED, 1)),
                true, false, 4));
        ProductionQueueModel.Outcome countActive = QueueEntryStateMachine.setCount(planning, "a", 9);
        assertFalse(countActive.accepted());
        assertEquals("RTS-EXEC-026", countActive.code());
        assertEquals(planning, countActive.state());
        ProductionQueueModel.Outcome remove = QueueEntryStateMachine.removeEntry(planning, "a");
        assertFalse(remove.accepted());
        assertEquals("RTS-EXEC-026", remove.code());
        assertEquals(planning, remove.state());
        ProductionQueueModel.Outcome startB = QueueEntryStateMachine.startEntry(planning, "b");
        assertFalse(startB.accepted());
        assertEquals("RTS-EXEC-026", startB.code());
        assertEquals("another_entry_active", startB.reason());
        ProductionQueueModel.Outcome countExecuting = QueueEntryStateMachine.setCount(QueueFixtures.state(
                QueueFixtures.queue("q", ScopeId.solo("test"), "a", List.of(
                        QueueFixtures.entry("a", "test:torch", 3, QueueEntryState.EXECUTING, 0),
                        QueueFixtures.entry("b", "test:plate", 4, QueueEntryState.QUEUED, 1)),
                        true, false, 4)), "a", 7);
        assertFalse(countExecuting.accepted());
        assertEquals("RTS-EXEC-026", countExecuting.code());

        ProductionQueueModel.Outcome queuedCount = QueueEntryStateMachine.setCount(
                QueueFixtures.state(QueueFixtures.queue("q", ScopeId.solo("test"), null,
                        List.of(QueueFixtures.entry("b", "test:plate", 4, QueueEntryState.QUEUED, 0)),
                        false, true, 4)), "b", 7);
        assertTrue(queuedCount.accepted() && queuedCount.changed());
        assertEquals(7, QueueFixtures.entry(queuedCount.state(), "b").count());
        assertEquals(5, queuedCount.state().queue().revision());
        assertEquals(0, queuedCount.state().queue().entries().get(0).orderIndex());
    }

    @Test
    void waitingManualCountRequiresAboveConfirmedAndTerminalRowsOnlyRemove() {
        ProductionQueueModel.State state = QueueFixtures.state(QueueFixtures.queue("q",
                ScopeId.solo("test"), "w", List.of(
                        QueueFixtures.entry("w", "test:torch", 5, QueueEntryState.WAITING_MANUAL, 0,
                                3, false, List.of(), Map.of()),
                        QueueFixtures.entry("c", "test:plate", 2, QueueEntryState.COMPLETED, 1, 2,
                                false, List.of(), Map.of()),
                        QueueFixtures.entry("f", "test:stick", 1, QueueEntryState.FAILED, 2),
                        QueueFixtures.entry("x", "test:coal", 1, QueueEntryState.CANCELLED, 3)),
                false, true, 7));
        ProductionQueueModel.Outcome tooLow = QueueEntryStateMachine.setCount(state, "w", 3);
        assertFalse(tooLow.accepted());
        assertEquals("RTS-EXEC-030", tooLow.code());
        ProductionQueueModel.Outcome raised = QueueEntryStateMachine.setCount(state, "w", 4);
        assertTrue(raised.changed());
        assertEquals(4, QueueFixtures.entry(raised.state(), "w").count());
        assertEquals(3, QueueFixtures.entry(raised.state(), "w").confirmedDone());
        for (String terminal : List.of("c", "f", "x")) {
            ProductionQueueModel.Outcome set = QueueEntryStateMachine.setCount(state, terminal, 9);
            assertFalse(set.accepted());
            assertEquals("RTS-EXEC-030", set.code());
            ProductionQueueModel.Outcome start = QueueEntryStateMachine.startEntry(state, terminal);
            assertFalse(start.accepted());
            assertEquals("RTS-EXEC-030", start.code());
        }
        ProductionQueueModel.Outcome removed = QueueEntryStateMachine.removeEntry(state, "c");
        assertTrue(removed.changed());
        assertEquals(List.of("w", "f", "x"),
                removed.state().queue().entries().stream().map(QueueEntry::entryId).toList());
        assertEquals(List.of(0, 1, 2), removed.state().queue().entries().stream()
                .map(QueueEntry::orderIndex).toList());
        ProductionQueueModel.Outcome removeWaiting = QueueEntryStateMachine.removeEntry(state, "w");
        assertTrue(removeWaiting.changed());
        assertNull(removeWaiting.state().queue().selectedEntryId());
        assertEquals(3, removeWaiting.state().queue().entries().size());
    }

    private static ProductionQueueModel.State queue(long revision, List<QueueEntry> entries) {
        return QueueFixtures.state(QueueFixtures.queue("q", ScopeId.solo("test"), null, entries,
                false, true, revision));
    }

    private static void assertRejected(QueueMergePolicy.EnqueuePlan plan,
            ProductionQueueModel.State original) {
        assertFalse(plan.accepted());
        assertEquals("RTS-EXEC-030", plan.code());
        assertNull(plan.entry());
        assertEquals(original, plan.state());
        assertEquals(2, plan.state().queue().revision());
    }
}
