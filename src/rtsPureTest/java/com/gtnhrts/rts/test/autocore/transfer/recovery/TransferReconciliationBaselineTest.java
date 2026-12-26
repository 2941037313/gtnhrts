package com.gtnhrts.rts.test.autocore.transfer.recovery;

import static org.junit.jupiter.api.Assertions.*;
import static com.gtnhrts.rts.test.autocore.transfer.recovery.TransferRecoveryPlannerTest.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.autocore.transfer.recovery.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TransferReconciliationBaselineTest {
    private final TransferRecoveryPlanner planner = new TransferRecoveryPlanner();
    @Test void unconfirmedReceiptWithPartialPhysicalLossLeavesResidualUnconfirmedNotRetryable() {
        TransferPlan p = plan("u", 1, 5); TransferRecoveryRecord r = record("iu", p, 5, 0,
                List.of(receipt(p, 0, 0, 0, ReceiptState.UNCONFIRMED)), Set.of(0), 1L);
        TransferStepVerdict v = reconcile(r, 3, 0, 10).verdicts().get(0);
        assertEquals(StepReconciliation.UNCONFIRMED, v.state()); assertEquals(0, v.confirmed()); assertEquals(2, v.lost());
        assertEquals(3, v.unconfirmed()); assertEquals(0, v.retryable()); assertEquals("RTS-RES-012", v.diagnosticCode());
    }
    @Test void missingBaselineNeverInfersFromCurrentInventory() {
        TransferPlan p = plan("nobase", 1, 5); TransferRecoveryRecord r = new TransferRecoveryRecord("inobase", p, null,
                List.of(), Set.of(0), 1L);
        TransferRecoveryReport report = planner.reconcile(new TransferRecoveryRequest(r,
                snap(SOURCE, 0, 0, Confidence.OBSERVED, 10), snap(DEST, 0, 5, Confidence.OBSERVED, 10), 10), TransferRecoveryPolicy.standard());
        TransferStepVerdict v = report.verdicts().get(0);
        assertEquals(StepReconciliation.UNCONFIRMED, v.state()); assertEquals(5, v.unconfirmed()); assertEquals(0, v.confirmed());
        assertEquals("RTS-RES-001", v.diagnosticCode()); assertEquals(TransferRecoveryStatus.NEEDS_ATTENTION, report.status()); assertFalse(report.newPlanAllowed());
        assertEquals("missing", v.evidence().get("baseline_issue"));
    }
    @Test void sameStorageInspectionUsesPerSlotDeltasOnce() {
        StorageId same = new StorageId("shared");
        StorageRef ref = new StorageRef(same, "vanilla.chest");
        TransferStep step = new TransferStep(0, new SlotRef(same, 0), new SlotRef(same, 1), STONE, 5, Unit.COUNT, false);
        TransferPlan p = new TransferPlan("same", ref, ref, TransferPolicy.exactDefault(), List.of(step), 0L);
        StorageSnapshot base = new StorageSnapshot(same, 0, 1L, Source.CONTAINER, Confidence.OBSERVED,
                List.of(new StorageEntry(new SlotRef(same, 0), STONE, 5, Unit.COUNT, 64, Confidence.OBSERVED, 0)), List.of());
        StorageSnapshot now = new StorageSnapshot(same, 10, 1L, Source.CONTAINER, Confidence.OBSERVED,
                List.of(new StorageEntry(new SlotRef(same, 1), STONE, 5, Unit.COUNT, 64, Confidence.OBSERVED, 10)), List.of());
        TransferRecoveryRecord r = new TransferRecoveryRecord("isame", p, new TransferRecoveryBaseline(0, base, base), List.of(), Set.of(0), 1L);
        TransferRecoveryReport report = planner.reconcile(new TransferRecoveryRequest(r, now, now, 10));
        assertEquals(StepReconciliation.CONFIRMED, report.verdicts().get(0).state()); assertEquals(TransferRecoveryStatus.RECONCILED, report.status());
    }
    @Test void multipleStepsConsumeFreshSlotDeltaOnlyOnce() {
        TransferPlan p = plan("two", 2, 5); TransferRecoveryRecord r = record("itwo", p, 10, 0, List.of(), Set.of(0, 1), 1L);
        TransferRecoveryReport report = reconcile(r, 0, 10, 10);
        assertEquals(List.of(StepReconciliation.CONFIRMED, StepReconciliation.CONFIRMED),
                report.verdicts().stream().map(TransferStepVerdict::state).toList());
        assertEquals(5, report.verdicts().get(0).confirmed()); assertEquals(5, report.verdicts().get(1).confirmed());
        assertEquals(TransferRecoveryStatus.RECONCILED, report.status());
    }
    @Test void duplicateFreshObservationDoesNotReconfirmOrConsumeTwice() {
        TransferPlan p = plan("one", 1, 5); TransferRecoveryRecord r = record("ione", p, 5, 0, List.of(), Set.of(0), 1L);
        TransferRecoveryRequest request = new TransferRecoveryRequest(r, snap(SOURCE, 0, 0, Confidence.OBSERVED, 10),
                snap(DEST, 0, 5, Confidence.OBSERVED, 10), 10);
        TransferRecoveryReport first = planner.reconcile(request), second = planner.reconcile(request);
        assertEquals(first, second); assertEquals(first.recoveryId(), second.recoveryId());
        assertEquals(5, first.verdicts().get(0).confirmed()); assertEquals(0, first.verdicts().get(0).retryable());
    }
}
