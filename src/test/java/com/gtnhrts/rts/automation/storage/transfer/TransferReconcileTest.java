package com.gtnhrts.rts.automation.storage.transfer;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.autocore.transfer.exec.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TransferReconcileTest {
    private static final ItemKey STONE = ItemKey.of("minecraft:stone", 0, "");
    private static TransferResult unknownRun(TransferExecutorContractTest.Harness h, TransferPlan plan) {
        TransferRun run = h.executor.start(plan, 100);
        for (long t = 100; t <= 124; t++) { h.clock[0] = t; run.advance(t); }
        assertEquals(TransferStatus.UNCERTAIN, run.result().orElseThrow().status());
        assertEquals(ReceiptState.UNCONFIRMED, run.receipts().get(0).state());
        return run.result().orElseThrow();
    }
    private static StorageSnapshot snapshot(StorageId id, Source source, long amount, Confidence confidence, long at) {
        return new StorageSnapshot(id, at, 2L, source, confidence,
                amount == 0 ? List.of() : List.of(new StorageEntry(new SlotRef(id, 0), STONE, amount, Unit.COUNT, 64, confidence, at)), List.of());
    }
    @Test void observedFreshSnapshotsSettleUnconfirmedReceiptWithoutAnyNewClickOrMutation() {
        TransferExecutorContractTest.Harness h = new TransferExecutorContractTest.Harness(); TransferPlan plan = TransferExecutorContractTest.plan("reconcile", 16);
        TransferResult original = unknownRun(h, plan); int clicks = h.bridge.sentOps, closes = h.bridge.closedCount;
        h.storage.snapshots.put(new StorageId("chest"), snapshot(new StorageId("chest"), Source.CONTAINER, 0, Confidence.OBSERVED, 130));
        h.storage.snapshots.put(new StorageId("player"), snapshot(new StorageId("player"), Source.PLAYER_INVENTORY, 16, Confidence.OBSERVED, 130));
        TransferResult reconciled = h.executor.reconcile(plan, original.receipts(), 130);
        assertEquals(TransferStatus.COMPLETED, reconciled.status()); assertNull(reconciled.errorCode());
        assertEquals(ReceiptState.CONFIRMED, reconciled.receipts().get(0).state()); assertEquals(16, reconciled.receipts().get(0).confirmedAmount());
        assertEquals(ReceiptState.UNCONFIRMED, original.receipts().get(0).state(), "sealed original unchanged");
        assertEquals(original.receipts().get(0), h.executor.run("reconcile").orElseThrow().receipts().get(0));
        assertEquals(clicks, h.bridge.sentOps); assertEquals(closes, h.bridge.closedCount);
    }
    @Test void reconcileIsStableReadOnlyAndMissingUnknownOrUnmovedEvidenceStaysUncertain() {
        TransferExecutorContractTest.Harness h = new TransferExecutorContractTest.Harness(); TransferPlan plan = TransferExecutorContractTest.plan("reconcile-none", 16);
        TransferResult original = unknownRun(h, plan);
        assertEquals(TransferResult.class, h.executor.reconcile(plan, original.receipts(), 130).getClass());
        TransferResult none = h.executor.reconcile(plan, original.receipts(), 130);
        assertEquals(TransferStatus.UNCERTAIN, none.status()); assertEquals(original.receipts(), none.receipts());
        h.storage.snapshots.put(new StorageId("chest"), snapshot(new StorageId("chest"), Source.CONTAINER, 16, Confidence.OBSERVED, 131));
        h.storage.snapshots.put(new StorageId("player"), snapshot(new StorageId("player"), Source.PLAYER_INVENTORY, 0, Confidence.OBSERVED, 131));
        TransferResult unmoved = h.executor.reconcile(plan, original.receipts(), 131);
        assertEquals(TransferStatus.UNCERTAIN, unmoved.status()); assertEquals(original.receipts(), unmoved.receipts());
        h.storage.snapshots.put(new StorageId("chest"), snapshot(new StorageId("chest"), Source.CONTAINER, 0, Confidence.UNKNOWN, 132));
        h.storage.snapshots.put(new StorageId("player"), snapshot(new StorageId("player"), Source.PLAYER_INVENTORY, 16, Confidence.UNKNOWN, 132));
        TransferResult unknownConfidence = h.executor.reconcile(plan, original.receipts(), 132);
        assertEquals(TransferStatus.UNCERTAIN, unknownConfidence.status());
        h.storage.snapshots.put(new StorageId("chest"), snapshot(new StorageId("chest"), Source.CONTAINER, 0, Confidence.OBSERVED, 133));
        h.storage.snapshots.put(new StorageId("player"), snapshot(new StorageId("player"), Source.PLAYER_INVENTORY, 16, Confidence.OBSERVED, 133));
        TransferResult first = h.executor.reconcile(plan, original.receipts(), 133), second = h.executor.reconcile(plan, original.receipts(), 133);
        assertEquals(first, second); assertEquals(TransferStatus.COMPLETED, first.status());
        assertEquals(1, h.bridge.sentOps, "reconcile never sends a click");
    }
    @Test void destinationOnlyIncrementReconcilesAsLostPartialNotConfirmed() {
        TransferExecutorContractTest.Harness h = new TransferExecutorContractTest.Harness(); TransferPlan plan = TransferExecutorContractTest.plan("reconcile-lost", 16);
        TransferResult original = unknownRun(h, plan);
        h.storage.snapshots.put(new StorageId("chest"), snapshot(new StorageId("chest"), Source.CONTAINER, 0, Confidence.OBSERVED, 140));
        h.storage.snapshots.put(new StorageId("player"), snapshot(new StorageId("player"), Source.PLAYER_INVENTORY, 2, Confidence.OBSERVED, 140));
        TransferResult result = h.executor.reconcile(plan, original.receipts(), 140);
        assertEquals(TransferStatus.PARTIAL, result.status()); assertEquals("RTS-RES-012", result.errorCode());
        TransferReceipt derived = result.receipts().get(0); assertEquals(ReceiptState.LOST, derived.state()); assertEquals(2, derived.confirmedAmount()); assertEquals(14, derived.lostAmount());
        assertEquals("true", derived.evidence().get("reconciled"));
    }
    @Test void reconcileDoesNotPromoteAlreadySealedSuccessOrDuplicateReceipts() {
        TransferExecutorContractTest.Harness h = new TransferExecutorContractTest.Harness();
        h.bridge.outcomes.add(new com.gtnhrts.rts.automation.interact.window.WindowGameBridge.ClickOutcome(com.gtnhrts.rts.api.interact.ClickStatus.ACCEPTED, 16));
        h.bridge.outcomes.add(new com.gtnhrts.rts.automation.interact.window.WindowGameBridge.ClickOutcome(com.gtnhrts.rts.api.interact.ClickStatus.ACCEPTED, 16));
        TransferPlan plan = TransferExecutorContractTest.plan("sealed", 16); TransferRun run = h.executor.start(plan, 100);
        for (long t = 100; t <= 105; t++) { h.clock[0] = t; run.advance(t); }
        assertEquals(TransferStatus.COMPLETED, run.result().orElseThrow().status());
        TransferResult reconciled = h.executor.reconcile(plan, run.receipts(), 200);
        assertEquals(run.result().orElseThrow(), reconciled, "confirmed receipts are already final and untouched");
        assertThrows(IllegalArgumentException.class, () -> h.executor.reconcile(plan, List.of(new TransferReceipt("other@0", 0, STONE, 16, 0, 0, ReceiptState.UNCONFIRMED, Map.of(), 1)), 200));
    }
}
