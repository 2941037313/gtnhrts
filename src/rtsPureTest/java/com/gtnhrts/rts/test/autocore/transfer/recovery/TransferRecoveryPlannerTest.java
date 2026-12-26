package com.gtnhrts.rts.test.autocore.transfer.recovery;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.autocore.transfer.recovery.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TransferRecoveryPlannerTest {
    static final ItemKey STONE = ItemKey.of("minecraft:stone", 0, "");
    static final StorageId SOURCE = new StorageId("source"), DEST = new StorageId("dest");
    static final StorageRef SRC_REF = new StorageRef(SOURCE, "vanilla.chest"), DST_REF = new StorageRef(DEST, "player.inventory");
    static StorageSnapshot snap(StorageId id, int slot, long amount, Confidence confidence, long observedAt) {
        List<StorageEntry> entries = amount == 0 ? List.of() : List.of(new StorageEntry(new SlotRef(id, slot), STONE, amount,
                Unit.COUNT, 64, confidence, observedAt));
        return new StorageSnapshot(id, observedAt, 1L, Source.CONTAINER, confidence, entries, List.of());
    }
    static TransferPlan plan(String planId, int steps, long amount) {
        List<TransferStep> list = new ArrayList<>();
        for (int i = 0; i < steps; i++) list.add(new TransferStep(i, new SlotRef(SOURCE, 0), new SlotRef(DEST, 0), STONE, amount, Unit.COUNT, false));
        return new TransferPlan(planId, SRC_REF, DST_REF, TransferPolicy.exactDefault(), list, 0L);
    }
    static TransferRecoveryRecord record(String id, TransferPlan plan, long beforeSource, long beforeDest,
            List<TransferReceipt> receipts, Set<Integer> sent, long lastProgress) {
        TransferRecoveryBaseline baseline = new TransferRecoveryBaseline(0L,
                snap(SOURCE, 0, beforeSource, Confidence.OBSERVED, 0L), snap(DEST, 0, beforeDest, Confidence.OBSERVED, 0L));
        return new TransferRecoveryRecord(id, plan, baseline, receipts, sent, lastProgress);
    }
    static TransferReceipt receipt(TransferPlan plan, int step, long confirmed, long lost, ReceiptState state) {
        TransferStep s = plan.steps().get(step);
        return new TransferReceipt(plan.planId() + "@" + step, step, STONE, s.amount(), confirmed, lost, state, Map.of(), 10L);
    }
    static TransferRecoveryReport reconcile(TransferRecoveryRecord record, long nowSource, long nowDest, long tick) {
        return new TransferRecoveryPlanner().reconcile(new TransferRecoveryRequest(record,
                snap(SOURCE, 0, nowSource, Confidence.OBSERVED, tick), snap(DEST, 0, nowDest, Confidence.OBSERVED, tick), tick));
    }
    @Test void unconfirmedOrMissingReceiptIsConfirmedWhenBothFreshDeltasMatchRequested() {
        TransferPlan p = plan("p1", 1, 5); TransferRecoveryRecord r = record("i1", p, 5, 0,
                List.of(receipt(p, 0, 0, 0, ReceiptState.UNCONFIRMED)), Set.of(0), 1L);
        TransferRecoveryReport report = reconcile(r, 0, 5, 10);
        TransferStepVerdict v = report.verdicts().get(0);
        assertEquals(StepReconciliation.CONFIRMED, v.state()); assertEquals(5, v.confirmed()); assertEquals(0, v.lost()); assertEquals(0, v.unconfirmed());
        assertEquals(TransferRecoveryStatus.RECONCILED, report.status()); assertEquals(RecoveryNextAction.NONE, report.nextAction());
        assertFalse(report.newPlanAllowed());
    }
    @Test void partialReceiptAndMatchingFreshDeltasLeaveOnlyRetryableResidual() {
        TransferPlan p = plan("p2", 1, 5); TransferRecoveryRecord r = record("i2", p, 5, 0,
                List.of(receipt(p, 0, 3, 0, ReceiptState.PARTIAL)), Set.of(0), 1L);
        TransferRecoveryReport report = reconcile(r, 2, 3, 10); TransferStepVerdict v = report.verdicts().get(0);
        assertEquals(StepReconciliation.PARTIAL, v.state()); assertEquals(3, v.confirmed()); assertEquals(0, v.lost());
        assertEquals(0, v.unconfirmed()); assertEquals(2, v.retryable()); assertEquals(TransferRecoveryStatus.PARTIAL, report.status());
        assertEquals(RecoveryNextAction.REREAD_THEN_NEW_PLAN, report.nextAction()); assertTrue(report.newPlanAllowed()); assertEquals(List.of(0), report.retryableStepIndexes());
    }
    @Test void sentWithoutReceiptSourceDropOnlyIsLostAndNeedsPlayerAttention() {
        TransferPlan p = plan("p3", 1, 5); TransferRecoveryRecord r = record("i3", p, 5, 0, List.of(), Set.of(0), 1L);
        TransferRecoveryReport report = reconcile(r, 0, 0, 10); TransferStepVerdict v = report.verdicts().get(0);
        assertEquals(StepReconciliation.LOST, v.state()); assertEquals(0, v.confirmed()); assertEquals(5, v.lost()); assertEquals(0, v.retryable());
        assertEquals("RTS-RES-012", v.diagnosticCode()); assertEquals(TransferRecoveryStatus.NEEDS_ATTENTION, report.status());
        assertEquals(RecoveryNextAction.AWAIT_PLAYER_ATTENTION, report.nextAction()); assertFalse(report.newPlanAllowed()); assertTrue(report.retryableStepIndexes().isEmpty());
    }
    @Test void confirmedReceiptNeverDowngradesWhenSomeoneElseRemovesOutputLater() {
        TransferPlan p = plan("p4", 1, 5); TransferRecoveryRecord r = record("i4", p, 5, 0,
                List.of(receipt(p, 0, 5, 0, ReceiptState.CONFIRMED)), Set.of(0), 1L);
        TransferStepVerdict v = reconcile(r, 2, 3, 10).verdicts().get(0);
        assertEquals(StepReconciliation.CONFIRMED, v.state()); assertEquals(5, v.confirmed()); assertEquals(0, v.lost()); assertEquals(0, v.retryable());
    }
    @Test void partialReceiptPlusPhysicalShortfallRecordsLostRemainingAndForbidsNewPlan() {
        TransferPlan p = plan("p5", 1, 5); TransferRecoveryRecord r = record("i5", p, 5, 0,
                List.of(receipt(p, 0, 2, 0, ReceiptState.PARTIAL)), Set.of(0), 1L);
        TransferRecoveryReport report = reconcile(r, 0, 2, 10); TransferStepVerdict v = report.verdicts().get(0);
        assertEquals(StepReconciliation.PARTIAL, v.state()); assertEquals(2, v.confirmed()); assertEquals(3, v.lost()); assertEquals(0, v.retryable());
        assertEquals("RTS-RES-012", v.diagnosticCode()); assertEquals(TransferRecoveryStatus.NEEDS_ATTENTION, report.status());
        assertFalse(report.newPlanAllowed()); assertEquals(RecoveryNextAction.AWAIT_PLAYER_ATTENTION, report.nextAction());
        assertEquals("RTS-RES-012", report.diagnostics().get(0).code()); assertTrue(report.diagnostics().get(0).messageKey().startsWith("rts.automation.storage.recovery."));
    }
}
