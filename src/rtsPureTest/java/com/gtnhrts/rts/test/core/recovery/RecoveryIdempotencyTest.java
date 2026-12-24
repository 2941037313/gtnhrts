package com.gtnhrts.rts.test.core.recovery;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.core.action.*;
import com.gtnhrts.rts.core.recovery.*;
import java.util.List;
import org.junit.jupiter.api.Test;

final class RecoveryIdempotencyTest {
    @Test
    void sameInstanceSecondRecoverReturnsCachedResultWithoutAnyWrites() {
        RecoverySequenceTest.Harness h = new RecoverySequenceTest.Harness();
        TaskId id = h.port.add(TaskState.READY, 2L);
        RecoveryResult first = h.coordinator.recover();
        int saves = h.store.saves;
        int loads = h.store.loads;
        int events = h.port.events.size();
        RecoveryResult second = h.coordinator.recover();
        assertSame(first, second);
        assertSame(first, h.coordinator.lastResult());
        assertEquals(saves, h.store.saves);
        assertEquals(loads, h.store.loads);
        assertEquals(events, h.port.events.size());
        assertEquals(TaskState.PAUSED, h.port.get(id).state());
    }

    @Test
    void crossSessionStillUncertainDoesNotAppendDuplicateResultAndRemainsNeedsAttention() {
        RecoverySequenceTest.Harness h = new RecoverySequenceTest.Harness();
        TaskId id = h.port.add(TaskState.READY, 2L);
        h.handler.byTask.put(id, InstructionStatus.UNCERTAIN);
        InstructionId instructionId = h.seedUncertain(id);
        RecoveryResult first = h.coordinator.recover();
        assertTrue(first.completed());
        assertEquals(TaskState.NEEDS_ATTENTION, h.port.get(id).state());
        int records = h.log.records.size();
        int saves = h.store.saves;
        RecoveryResult second = h.newCoordinator().recover();
        assertTrue(second.completed());
        assertEquals(TaskState.NEEDS_ATTENTION, h.port.get(id).state());
        assertEquals(List.of(id), second.report().tasksNeedingAttention());
        assertEquals(List.of(instructionId), second.report().unconfirmedInstructions());
        assertEquals(records, h.log.records.size());
        assertEquals(saves + 2, h.store.saves);
        assertTrue(h.store.record.completed());
        assertEquals(RecoveryTaskOutcome.Disposition.NEEDS_ATTENTION,
                h.store.record.outcomes().get(0).disposition());
    }

    @Test
    void previouslyUncertainInstructionCanBeConfirmedOnLaterSessionAndTaskPaused() {
        RecoverySequenceTest.Harness h = new RecoverySequenceTest.Harness();
        TaskId id = h.port.add(TaskState.READY, 2L);
        h.handler.byTask.put(id, InstructionStatus.UNCERTAIN);
        InstructionId instructionId = h.seedUncertain(id);
        RecoveryResult first = h.coordinator.recover();
        assertEquals(TaskState.NEEDS_ATTENTION, h.port.get(id).state());
        assertEquals("RTS-CORE-009", h.port.get(id).failure().code());
        int records = h.log.records.size();
        h.handler.byTask.put(id, InstructionStatus.COMPLETED);
        RecoveryResult second = h.newCoordinator().recover();
        assertTrue(second.completed());
        assertEquals(TaskState.PAUSED, h.port.get(id).state());
        assertNull(h.port.get(id).failure());
        assertTrue(second.report().unconfirmedInstructions().isEmpty());
        assertTrue(second.report().tasksNeedingAttention().isEmpty());
        assertEquals(List.of(id), second.report().tasksToPause());
        assertEquals(records + 1, h.log.records.size());
        ReplayedInstruction entry = h.executor.replayJournal().instructions().stream()
                .filter(e -> e.instruction().id().equals(instructionId)).findFirst().orElseThrow();
        assertEquals(JournalPhase.TERMINAL, entry.phase());
        assertEquals(InstructionStatus.COMPLETED, entry.lastResult().status());
    }

    @Test
    void existingConfirmedTerminalResultIsSkippedWithoutReconcileOrLogAppend() {
        RecoverySequenceTest.Harness h = new RecoverySequenceTest.Harness();
        TaskId id = h.port.add(TaskState.READY, 2L);
        h.seedDispatched(id);
        RecoveryResult first = h.coordinator.recover();
        assertTrue(first.completed());
        int records = h.log.records.size();
        int reconcileCalls = h.handler.reconcileCalls;
        h.handler.reconcileFailure = new IllegalStateException("must not reconcile terminal");
        RecoveryResult second = h.newCoordinator().recover();
        assertTrue(second.completed());
        assertEquals(TaskState.PAUSED, h.port.get(id).state());
        assertEquals(records, h.log.records.size());
        assertEquals(reconcileCalls, h.handler.reconcileCalls);
        assertEquals(InstructionStatus.COMPLETED,
                h.executor.replayJournal().instructions().get(0).lastResult().status());
    }
}
