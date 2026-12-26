package com.gtnhrts.rts.test.autocore.transfer.recovery;

import static org.junit.jupiter.api.Assertions.*;
import static com.gtnhrts.rts.test.autocore.transfer.recovery.TransferRecoveryPlannerTest.*;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.autocore.transfer.recovery.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TransferRecoveryDecisionTest {
    private final TransferRecoveryPlanner planner = new TransferRecoveryPlanner();
    @Test void neverSentStepsAreRetryableNothingToRecoverWithoutAnyFakeSuccess() {
        TransferRecoveryRecord r = record("none", plan("none", 1, 5), 5, 0, List.of(), Set.of(), 1L);
        TransferRecoveryReport report = reconcile(r, 5, 0, 10);
        assertEquals(StepReconciliation.NOT_SENT, report.verdicts().get(0).state());
        assertEquals(TransferRecoveryStatus.NOTHING_TO_RECOVER, report.status());
        assertTrue(report.newPlanAllowed()); assertEquals(RecoveryNextAction.REREAD_THEN_NEW_PLAN, report.nextAction());
        assertEquals(List.of(0), report.retryableStepIndexes()); assertEquals(0, report.verdicts().get(0).confirmed());
    }
    @Test void retryableResidualWithoutFreshBothEndpointsRequiresAttentionAndNoNewPlan() {
        TransferPlan p = plan("stale", 1, 5); TransferRecoveryRecord r = record("istale", p, 5, 0,
                List.of(receipt(p, 0, 3, 0, ReceiptState.PARTIAL)), Set.of(0), 1L);
        TransferRecoveryReport report = planner.reconcile(new TransferRecoveryRequest(r, null,
                snap(DEST, 0, 3, Confidence.OBSERVED, 10), 10));
        assertEquals(TransferRecoveryStatus.NEEDS_ATTENTION, report.status()); assertFalse(report.newPlanAllowed());
        assertEquals(RecoveryNextAction.AWAIT_PLAYER_ATTENTION, report.nextAction());
        assertEquals(2, report.verdicts().get(0).retryable()); assertEquals(StepReconciliation.PARTIAL, report.verdicts().get(0).state());
    }
    @Test void overstepBudgetReportsAttentionWithExistingCodeNoVerdictsAndNoFailure() {
        TransferRecoveryRecord r = record("large", plan("large", 3, 1), 3, 0, List.of(), Set.of(), 1L);
        TransferRecoveryReport report = planner.reconcile(new TransferRecoveryRequest(r,
                snap(SOURCE, 0, 3, Confidence.OBSERVED, 10), snap(DEST, 0, 0, Confidence.OBSERVED, 10), 10),
                new TransferRecoveryPolicy(2, 100, 2));
        assertEquals(TransferRecoveryStatus.NEEDS_ATTENTION, report.status()); assertTrue(report.verdicts().isEmpty());
        assertEquals(RecoveryNextAction.AWAIT_PLAYER_ATTENTION, report.nextAction()); assertFalse(report.newPlanAllowed());
        assertEquals("RTS-RES-015", report.diagnostics().get(0).code()); assertEquals("rts.automation.storage.recovery.diag.recordLimit", report.diagnostics().get(0).messageKey());
    }
    @Test void reportIdentityIsDeterministicAndContainsNoClickOrPlanReplayFields() {
        TransferPlan p = plan("old-plan", 1, 5); TransferRecoveryRecord r = record("intent-7", p, 5, 0,
                List.of(receipt(p, 0, 3, 0, ReceiptState.PARTIAL)), Set.of(0), 1L);
        TransferRecoveryReport first = reconcile(r, 2, 3, 10), second = reconcile(r, 2, 3, 10);
        assertEquals(first, second); assertEquals("intent-7@10:10/10", first.recoveryId());
        assertEquals(10, first.observedAtTick()); assertEquals(2, first.verdicts().get(0).retryable());
        assertFalse(first.toString().contains("ClickOp"));
        for (var component : TransferRecoveryReport.class.getRecordComponents())
            assertFalse(component.getType().getTypeName().contains("Click"));
        assertThrows(UnsupportedOperationException.class, () -> first.verdicts().clear());
        assertThrows(UnsupportedOperationException.class, () -> first.retryableStepIndexes().add(9));
    }
    @Test void policyAndMessageKeyBoundsAreStrict() {
        TransferRecoveryPolicy p = TransferRecoveryPolicy.standard();
        assertEquals(256, p.maxSteps()); assertEquals(100L, p.reopenTimeoutTicks()); assertEquals(2, p.maxReopenAttempts());
        assertThrows(IllegalArgumentException.class, () -> new TransferRecoveryPolicy(0, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new TransferRecoveryDiagnostic("RTS-RES-001", "bad.key", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new TransferRecoveryDiagnostic("UNKNOWN", "rts.automation.storage.recovery.diag.lost", Map.of()));
    }
}
