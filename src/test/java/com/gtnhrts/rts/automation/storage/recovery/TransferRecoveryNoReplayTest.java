package com.gtnhrts.rts.automation.storage.recovery;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.storage.TransferReceipt;
import com.gtnhrts.rts.api.storage.ReceiptState;
import com.gtnhrts.rts.autocore.transfer.recovery.*;
import com.gtnhrts.rts.automation.interact.diag.*;
import java.lang.reflect.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TransferRecoveryNoReplayTest {
    private static final TransferRecoveryPolicy QUICK = new TransferRecoveryPolicy(256, 2L, 2);
    @Test void recoveryReportExposesAdviceOnlyNeverClickOrReplayCommands() {
        RecoveryHarness h = new RecoveryHarness(QUICK); TransferRecoveryHandle handle = h.coordinator.begin(RecoveryHarness.partialRecord("advice"), 10L);
        h.source.add(RecoveryHarness.readSourceAt(2, 10)); h.dest.add(RecoveryHarness.readDestAt(3, 10));
        handle.tick(10); handle.tick(11); TransferRecoveryOutcome outcome = handle.tick(12);
        assertTrue(outcome.newPlanAllowed()); assertEquals(RecoveryNextAction.REREAD_THEN_NEW_PLAN, outcome.report().nextAction());
        assertTrue(outcome.report().retryableStepIndexes().equals(List.of(0)));
        String rendered = outcome.report().toString() + " " + outcome;
        assertFalse(rendered.contains("opId")); assertFalse(rendered.contains("ClickOp")); assertFalse(rendered.contains("#"));
        for (Class<?> type : List.of(TransferRecoveryReport.class, TransferRecoveryRequest.class, TransferRecoveryOutcome.class)) {
            for (Field field : type.getDeclaredFields()) {
                String name = field.getType().getName();
                assertFalse(name.contains("ClickOp") || name.contains("ClickReceipt") || name.contains("WindowExecutor"), type.getSimpleName() + "." + field.getName());
            }
        }
        for (Method method : TransferRecoveryAccess.class.getDeclaredMethods()) {
            assertEquals(2, TransferRecoveryAccess.class.getDeclaredMethods().length);
            assertFalse(method.getName().matches("click|clickOp|send|execute|replay|write|reset"), method.getName());
        }
        assertEquals(1, h.reads.stream().filter(r -> r.id().equals(RecoveryHarness.SOURCE)).count());
        assertEquals(1, h.reads.stream().filter(r -> r.id().equals(RecoveryHarness.DEST)).count());
    }
    @Test void sealedRecordReceiptsAndOriginalIntentAreNeverMutatedByReconcile() {
        RecoveryHarness h = new RecoveryHarness(QUICK); TransferRecoveryRecord record = RecoveryHarness.partialRecord("immutable");
        TransferReceipt before = record.receipts().get(0); Set<Integer> sentBefore = Set.copyOf(record.sentSteps());
        TransferRecoveryHandle handle = h.coordinator.begin(record, 10L); h.source.add(RecoveryHarness.readSourceAt(2, 10)); h.dest.add(RecoveryHarness.readDestAt(3, 10));
        handle.tick(10); handle.tick(11); TransferRecoveryOutcome outcome = handle.tick(12);
        assertSame(before, record.receipts().get(0)); assertEquals(ReceiptState.PARTIAL, before.state()); assertEquals(sentBefore, record.sentSteps());
        assertEquals("immutable", outcome.report().intentId()); assertNotEquals(record.plan().planId(), outcome.report().recoveryId());
        assertThrows(UnsupportedOperationException.class, () -> record.receipts().add(before));
        assertThrows(UnsupportedOperationException.class, () -> record.sentSteps().add(1));
        assertThrows(UnsupportedOperationException.class, () -> outcome.report().verdicts().clear());
    }
    @Test void repeatedReconcileAndRepeatedFailureTicksDoNotReplayOrEmitDuplicates() {
        RecoveryHarness h = new RecoveryHarness(QUICK); TransferRecoveryRecord record = RecoveryHarness.partialRecord("dedupe");
        TransferRecoveryHandle handle = h.coordinator.begin(record, 10L);
        h.source.add(RecoveryHarness.openFailed()); h.source.add(RecoveryHarness.readSourceAt(2, 11));
        h.dest.add(RecoveryHarness.readDestAt(3, 12));
        handle.tick(10); int afterFailure = h.reads.size(); int eventsAfterFailure = h.events.size();
        handle.tick(10); assertEquals(afterFailure, h.reads.size(), "same tick never retries"); assertEquals(eventsAfterFailure, h.events.size());
        handle.tick(11); handle.tick(12); TransferRecoveryOutcome done = handle.tick(13);
        assertEquals(done, handle.tick(13)); assertEquals(done, handle.tick(14)); assertEquals(done, handle.tick(12));
        assertEquals(3, h.reads.size()); assertEquals(eventsAfterFailure, h.events.size(), "terminal/repeated ticks never emit diagnostics");
        TransferRecoveryReport again = new TransferRecoveryPlanner().reconcile(new TransferRecoveryRequest(record,
                RecoveryHarness.snap(RecoveryHarness.SOURCE, 0, 2, com.gtnhrts.rts.api.storage.Confidence.OBSERVED, 13),
                RecoveryHarness.snap(RecoveryHarness.DEST, 0, 3, com.gtnhrts.rts.api.storage.Confidence.OBSERVED, 13), 13));
        assertEquals(done.report().verdicts().get(0).confirmed(), again.verdicts().get(0).confirmed());
        assertEquals(ReceiptState.PARTIAL, record.receipts().get(0).state());
    }
    @Test void p048MapperRecordsFailureEvidenceWithoutGeneratingCommands() {
        RecoveryHarness h = new RecoveryHarness(QUICK); RecoveryEvidenceMapper mapper = new RecoveryEvidenceMapper();
        TransferRecoveryReadOutcome wrong = TransferRecoveryReadOutcome.failure(TransferRecoveryReadStatus.WRONG_WINDOW, "RTS-INT-005", "sess-1", null, null);
        InteractionDiagFacts facts = mapper.toDiagFacts("intent", wrong, 20L);
        assertEquals("RTS-INT-004", facts.reasonCode()); assertEquals(20L, facts.observedAtTick());
        InteractionDiagReport report = mapper.toDiagnosticReport(h.recorder, "intent", wrong, 20L);
        assertNotNull(report); assertEquals("RTS-INT-004", report.entry().reasonCode());
        assertTrue(report.view().actions().isEmpty()); assertNull(report.view().exportRef()); assertTrue(report.view().taskId() == null);
        assertEquals(1, h.events.size()); assertEquals(report, mapper.toDiagnosticReport(h.recorder, "intent", wrong, 20L));
        assertEquals(1, h.events.size(), "same P048 key is deduplicated");
        assertThrows(IllegalArgumentException.class, () -> mapper.toDiagFacts("intent", TransferRecoveryReadOutcome.read(
                RecoveryHarness.snap(RecoveryHarness.SOURCE, 0, 1, com.gtnhrts.rts.api.storage.Confidence.OBSERVED, 20), "s"), 20L));
    }
}
