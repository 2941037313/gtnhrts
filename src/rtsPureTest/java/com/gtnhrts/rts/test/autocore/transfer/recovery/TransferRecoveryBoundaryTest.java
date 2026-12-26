package com.gtnhrts.rts.test.autocore.transfer.recovery;

import static org.junit.jupiter.api.Assertions.*;
import static com.gtnhrts.rts.test.autocore.transfer.recovery.TransferRecoveryPlannerTest.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.autocore.transfer.recovery.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TransferRecoveryBoundaryTest {
    private final TransferRecoveryPlanner planner = new TransferRecoveryPlanner();
    private TransferRecoveryReport withSource(TransferPlan p, String intent, StorageSnapshot sourceNow, int expectedCode) {
        TransferRecoveryRecord r = record(intent, p, 5, 0, List.of(), Set.of(0), 1L);
        return planner.reconcile(new TransferRecoveryRequest(r, sourceNow, snap(DEST, 0, 0, Confidence.OBSERVED, 10), 10));
    }
    @Test void unknownOrStaleTrySourceDoesNotInferAndSealsFullUnconfirmed() {
        TransferPlan p = plan("u", 1, 5);
        for (StorageSnapshot invalid : Arrays.asList(
                snap(SOURCE, 0, 0, Confidence.UNKNOWN, 10),
                snap(SOURCE, 0, 0, Confidence.ESTIMATED, 10),
                snap(SOURCE, 0, 0, Confidence.OBSERVED, 0),
                null)) {
            TransferRecoveryReport report = withSource(p, "invalid", invalid, 0);
            TransferStepVerdict v = report.verdicts().get(0);
            assertEquals(StepReconciliation.UNCONFIRMED, v.state()); assertEquals(5, v.unconfirmed()); assertEquals(0, v.confirmed());
            assertEquals("RTS-RES-001", v.diagnosticCode()); assertEquals(TransferRecoveryStatus.NEEDS_ATTENTION, report.status());
            assertFalse(report.newPlanAllowed());
        }
    }
    @Test void mismatchedStorageIdentityIsStableRes005() {
        TransferPlan p = plan("wrong", 1, 5);
        TransferRecoveryReport report = withSource(p, "wrong", snap(DEST, 0, 0, Confidence.OBSERVED, 10), 0);
        assertEquals(StepReconciliation.UNCONFIRMED, report.verdicts().get(0).state());
        assertEquals("RTS-RES-005", report.verdicts().get(0).diagnosticCode());
    }
    @Test void outputIncreaseWithoutSourceDropNeverBecomesSuccess() {
        TransferPlan p = plan("ghost", 1, 5); TransferRecoveryRecord r = record("ighost", p, 5, 0, List.of(), Set.of(0), 1L);
        TransferStepVerdict v = reconcile(r, 5, 5, 10).verdicts().get(0);
        assertEquals(StepReconciliation.UNCONFIRMED, v.state()); assertEquals(0, v.confirmed()); assertEquals(5, v.unconfirmed());
        assertEquals("RTS-RES-017", v.diagnosticCode());
    }
    @Test void baselineSnapshotMismatchAndClockRewindAreRejectedStructurally() {
        TransferPlan p = plan("bad", 1, 5);
        StorageSnapshot wrong = snap(DEST, 0, 5, Confidence.OBSERVED, 0);
        assertThrows(IllegalArgumentException.class, () -> new TransferRecoveryRecord("i", p,
                new TransferRecoveryBaseline(0, wrong, null), List.of(), Set.of(0), 1L));
        TransferRecoveryRecord valid = record("ok", p, 5, 0, List.of(), Set.of(0), 5L);
        assertThrows(IllegalArgumentException.class, () -> new TransferRecoveryRequest(valid, null, null, 4L));
    }
    @Test void receiptShapeMustBeUniqueSentAndMatchPlan() {
        TransferPlan p = plan("shape", 1, 5);
        TransferReceipt partial = receipt(p, 0, 1, 0, ReceiptState.PARTIAL);
        assertThrows(IllegalArgumentException.class, () -> record("dup", p, 5, 0, List.of(partial, partial), Set.of(0), 1L));
        assertThrows(IllegalArgumentException.class, () -> record("unsent", p, 5, 0, List.of(partial), Set.of(), 1L));
        assertThrows(IllegalArgumentException.class, () -> new TransferRecoveryRecord("bad-sent", p, null, List.of(), Set.of(3), 1L));
        TransferReceipt wrongKey = new TransferReceipt("x@0", 0, ItemKey.of("minecraft:dirt", 0, ""), 5, 1, 0, ReceiptState.PARTIAL, Map.of(), 1L);
        assertThrows(IllegalArgumentException.class, () -> record("wrong-key", p, 5, 0, List.of(wrongKey), Set.of(0), 1L));
    }
    @Test void verdictAndReportInvariantsRejectBadShapes() {
        assertThrows(IllegalArgumentException.class, () -> new TransferStepVerdict(0, StepReconciliation.CONFIRMED, 5, 4, 0, 0, 0, null, Map.of()));
        TransferStepVerdict v = new TransferStepVerdict(0, StepReconciliation.CONFIRMED, 5, 5, 0, 0, 0, null, Map.of("k", "v"));
        assertThrows(UnsupportedOperationException.class, () -> v.evidence().put("x", "y"));
        assertThrows(IllegalArgumentException.class, () -> new TransferRecoveryReport("r", "i", TransferRecoveryStatus.RECONCILED,
                List.of(v), List.of(), RecoveryNextAction.NONE, true, List.of(), 1L));
        assertThrows(IllegalArgumentException.class, () -> new TransferStepVerdict(0, StepReconciliation.UNCONFIRMED, 1, 0, 0, 0, 0, "BAD", Map.of()));
    }
}
