package com.gtnhrts.rts.test.core.recovery;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.ledger.ReservationDeniedException;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.core.recovery.*;
import java.util.List;
import org.junit.jupiter.api.Test;

final class RecoveryFailureTest {
    @Test
    void corruptOrNewerRecordLoadFailsClosedWithoutOverwriteOrTaskMigration() {
        RecoverySequenceTest.Harness h = new RecoverySequenceTest.Harness();
        TaskId id = h.port.add(TaskState.RECOVERING, 1L);
        h.store.loadFailures.add(new DataStoreException("RTS-DATA-002", "rts.core.data.corrupt"));
        RecoveryResult result = h.coordinator.recover();
        assertFalse(result.completed());
        assertEquals("RTS-CORE-012", result.code());
        assertEquals(RecoveryPhase.INIT, result.phase());
        assertTrue(result.report().diagnosticCodes().contains("RTS-CORE-012"));
        assertTrue(result.report().diagnosticCodes().contains("RTS-DATA-002"));
        assertFalse(h.coordinator.gate().allowsAutoRun());
        assertFalse(h.coordinator.completed());
        assertEquals(TaskState.RECOVERING, h.port.get(id).state());
        assertEquals(1L, h.port.get(id).revision());
        assertEquals(0, h.store.saves);
        assertNull(h.store.record);
        assertNotEquals(ControlOwner.AUTO, h.control.owner());
    }

    @Test
    void planSaveFailureReturns016KeepsGateClosedAndPreservesOldRecordAndRecoveringTasks() {
        RecoverySequenceTest.Harness h = new RecoverySequenceTest.Harness();
        TaskId id = h.port.add(TaskState.READY, 2L);
        RecoveryRecord old = new RecoveryRecord(1, 1L, 0L, RecoveryPhase.DONE, true,
                List.of(), List.of(), List.of());
        h.store.record = old;
        h.store.saveFailures.add(new DataStoreException("RTS-DATA-004", "rts.core.data.cas"));
        RecoveryResult result = h.coordinator.recover();
        assertFalse(result.completed());
        assertEquals("RTS-CORE-016", result.code());
        assertEquals(RecoveryPhase.PERSIST_PLAN, result.phase());
        assertTrue(result.report().diagnosticCodes().contains("RTS-CORE-016"));
        assertTrue(result.report().diagnosticCodes().contains("RTS-DATA-004"));
        assertFalse(h.coordinator.gate().allowsAutoRun());
        assertSame(old, h.store.record);
        assertEquals(1, h.store.saves);
        assertEquals(TaskState.RECOVERING, h.port.get(id).state());
        assertFalse(h.port.events.contains("pause:" + id));
        assertFalse(h.port.events.contains("deliver:" + id));
    }

    @Test
    void ledgerObservationFailureMarksEveryNonTerminalTaskNeedsAttentionAndSkipsRebuild() {
        RecoverySequenceTest.Harness h = new RecoverySequenceTest.Harness();
        TaskId id = h.port.add(TaskState.READY, 2L);
        h.probe.snapshots = List.of(new com.gtnhrts.rts.api.storage.StorageSnapshot(
                new com.gtnhrts.rts.api.storage.StorageId("chest-1"), 10L, 7L,
                com.gtnhrts.rts.api.storage.Source.CONTAINER,
                com.gtnhrts.rts.api.storage.Confidence.CONFIRMED, List.of(), List.of()));
        h.ledger.observeFailure = new ReservationDeniedException("RTS-RES-015");
        RecoveryResult result = h.coordinator.recover();
        assertTrue(result.completed());
        assertEquals(List.of(id), result.report().tasksNeedingAttention());
        assertTrue(result.report().tasksToPause().isEmpty());
        assertTrue(result.report().diagnosticCodes().contains("RTS-RES-015"));
        assertTrue(result.report().diagnosticCodes().contains("RTS-CORE-012"));
        assertEquals(TaskState.NEEDS_ATTENTION, h.port.get(id).state());
        assertEquals("RTS-CORE-012", h.port.get(id).failure().code());
        assertEquals(List.of("observe"), h.ledger.events);
        assertTrue(h.coordinator.gate().allowsAutoRun());
        assertTrue(result.completed());
    }

    @Test
    void driverDeliveryFailureIsIsolatedUpgradesOutcomeAndStillCompletes() {
        RecoverySequenceTest.Harness h = new RecoverySequenceTest.Harness();
        TaskId id = h.port.add(TaskState.READY, 2L);
        h.port.deliverFailures.put(id, new IllegalStateException("driver boom"));
        RecoveryResult result = h.coordinator.recover();
        assertTrue(result.completed());
        assertTrue(result.report().diagnosticCodes().contains("RTS-CORE-012"));
        assertEquals(List.of(id), result.report().tasksNeedingAttention());
        assertTrue(result.report().tasksToPause().isEmpty());
        assertEquals(RecoveryTaskOutcome.Disposition.NEEDS_ATTENTION, result.outcomes().get(0).disposition());
        TaskView view = h.port.get(id);
        assertEquals(TaskState.NEEDS_ATTENTION, view.state());
        assertEquals("RTS-CORE-012", view.failure().code());
        assertEquals(RecoveryTaskOutcome.Disposition.NEEDS_ATTENTION,
                h.store.record.outcomes().get(0).disposition());
        assertTrue(h.store.record.diagnosticCodes().contains("RTS-CORE-012"));
        assertTrue(h.coordinator.gate().allowsAutoRun());
    }

    @Test
    void reentrantRecoverThrowsIllegalStateExceptionAndLaterCallCanStillRun() {
        RecoverySequenceTest.Harness h = new RecoverySequenceTest.Harness();
        TaskId id = h.port.add(TaskState.READY, 2L);
        h.probe.onTick = () -> h.coordinator.recover();
        assertThrows(IllegalStateException.class, () -> h.coordinator.recover());
        assertFalse(h.coordinator.gate().allowsAutoRun());
        assertEquals(TaskState.READY, h.port.get(id).state());
        RecoveryResult result = h.coordinator.recover();
        assertTrue(result.completed());
        assertEquals(TaskState.PAUSED, h.port.get(id).state());
        assertTrue(h.coordinator.gate().allowsAutoRun());
    }
}
