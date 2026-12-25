package com.gtnhrts.rts.test.autocore.transfer.exec;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.autocore.transfer.exec.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TransferReconcilerTest {
    private static final ItemKey STONE = ItemKey.of("minecraft:stone", 0, "");
    private static final StorageId CHEST = new StorageId("chest"), PLAYER = new StorageId("player");
    private static final SlotRef CS = new SlotRef(CHEST, 0), PS = new SlotRef(PLAYER, 2);
    private static final WindowIdentity WINDOW = new WindowIdentity(new WorldPos(0, new BlockPos(0, 0, 0)), "vanilla.chest", 7, 1, 63, "layout");
    private static TransferPlan plan() {
        return new TransferPlan("plan", new StorageRef(CHEST, "vanilla.chest"), new StorageRef(PLAYER, "player.inventory"),
                TransferPolicy.exactDefault(), List.of(new TransferStep(0, CS, PS, STONE, 6, Unit.COUNT, false)), 0L);
    }
    private static TransferReceipt unknownReceipt() {
        TransferPlan plan = plan();
        StepObservation obs = new StepObservation(0, 6, 6, 0, 0, "", 0, "", 0,
                List.of(new ClickReceipt("plan#0#0", ClickStatus.UNKNOWN, 0, WINDOW, new Observation(20, 1, "unit", com.gtnhrts.rts.api.world.Confidence.OBSERVED), "RTS-INT-009")),
                true, false, 20, false);
        StepGesture g = new GesturePlanner().plan(plan.steps().get(0), new StepObservation(0, 6, 6, 0, 0, "", 0, "", 0, List.of(), true, false, 10, false), TransferExecPolicy.defaults());
        return new ReceiptClassifier().classify("plan", plan.steps().get(0), g, obs, TransferExecPolicy.defaults()).receipt();
    }
    private static StorageSnapshot snapshot(StorageId id, int slot, long amount, Confidence confidence, long at) {
        return new StorageSnapshot(id, at, 3L, Source.CONTAINER, confidence,
                amount == 0 ? List.of() : List.of(new StorageEntry(new SlotRef(id, slot), STONE, amount, Unit.COUNT, 64, confidence, at)), List.of());
    }
    @Test void observedIncrementsSettleUnknownReceiptWithoutMutatingSealedOriginal() {
        TransferPlan plan = plan(); TransferReceipt original = unknownReceipt();
        assertEquals(ReceiptState.UNCONFIRMED, original.state());
        Map<String,String> beforeEvidence = new HashMap<>(original.evidence());
        TransferResult result = new TransferReconciler().reconcile(plan, List.of(original), List.of(
                snapshot(CHEST, 0, 0, Confidence.OBSERVED, 30), snapshot(PLAYER, 2, 6, Confidence.OBSERVED, 30)), 30);
        assertEquals(TransferStatus.COMPLETED, result.status()); assertNull(result.errorCode());
        TransferReceipt settled = result.receipts().get(0);
        assertEquals(original.receiptId(), settled.receiptId()); assertEquals(ReceiptState.CONFIRMED, settled.state());
        assertEquals(6, settled.confirmedAmount()); assertEquals(0, settled.lostAmount()); assertEquals("true", settled.evidence().get("reconciled"));
        assertEquals(ReceiptState.UNCONFIRMED, original.state()); assertEquals(beforeEvidence, original.evidence(), "sealed input is never modified");
    }
    @Test void noObservedIncrementOrUnknownConfidenceKeepsUnconfirmedAndUncertain() {
        TransferPlan plan = plan(); TransferReceipt original = unknownReceipt(); TransferReconciler reconciler = new TransferReconciler();
        List<StorageSnapshot> noneMoved = List.of(snapshot(CHEST, 0, 6, Confidence.OBSERVED, 30), snapshot(PLAYER, 2, 0, Confidence.OBSERVED, 30));
        TransferResult unchanged = reconciler.reconcile(plan, List.of(original), noneMoved, 30);
        assertEquals(TransferStatus.UNCERTAIN, unchanged.status()); assertEquals(original, unchanged.receipts().get(0));
        List<StorageSnapshot> unknown = List.of(snapshot(CHEST, 0, 0, Confidence.UNKNOWN, 30), snapshot(PLAYER, 2, 6, Confidence.UNKNOWN, 30));
        assertEquals(unchanged, reconciler.reconcile(plan, List.of(original), unknown, 30));
        assertEquals(unchanged, reconciler.reconcile(plan, List.of(original), List.of(), 30));
    }
    @Test void partialAndLostObservationIsRecordedAsLostWithOnlyConfirmedDestinationCount() {
        TransferPlan plan = plan(); TransferResult result = new TransferReconciler().reconcile(plan, List.of(unknownReceipt()),
                List.of(snapshot(CHEST, 0, 0, Confidence.OBSERVED, 30), snapshot(PLAYER, 2, 2, Confidence.OBSERVED, 30)), 30);
        assertEquals(TransferStatus.PARTIAL, result.status()); assertEquals("RTS-RES-012", result.errorCode());
        TransferReceipt r = result.receipts().get(0); assertEquals(ReceiptState.LOST, r.state()); assertEquals(2, r.confirmedAmount()); assertEquals(4, r.lostAmount());
    }
    @Test void reconcileIsDeterministicRepeatableAndMissingReceiptsAreUncertainNotCompleted() {
        TransferPlan plan = plan(); TransferReceipt original = unknownReceipt(); TransferReconciler reconciler = new TransferReconciler();
        List<StorageSnapshot> observations = List.of(snapshot(CHEST, 0, 0, Confidence.OBSERVED, 30), snapshot(PLAYER, 2, 6, Confidence.OBSERVED, 30));
        TransferResult first = reconciler.reconcile(plan, List.of(original), observations, 30);
        TransferResult second = reconciler.reconcile(plan, List.of(original), observations, 30);
        assertEquals(first, second); assertThrows(UnsupportedOperationException.class, () -> first.receipts().clear());
        TransferResult missing = reconciler.reconcile(plan, List.of(), observations, 30);
        assertEquals(TransferStatus.UNCERTAIN, missing.status()); assertTrue(missing.receipts().isEmpty()); assertEquals("RTS-INT-009", missing.errorCode());
        TransferPlan twoSteps = new TransferPlan("plan", plan.from(), plan.to(), TransferPolicy.exactDefault(),
                List.of(plan.steps().get(0), new TransferStep(1, CS, PS, STONE, 1, Unit.COUNT, false)), 0L);
        TransferReceipt confirmed = new TransferReceipt("plan@0", 0, STONE, 6, 6, 0, ReceiptState.CONFIRMED, Map.of("state", "CONFIRMED"), 20);
        TransferResult partialList = reconciler.reconcile(twoSteps, List.of(confirmed), observations, 30);
        assertEquals(TransferStatus.PARTIAL, partialList.status(), "all sealed receipts confirmed is not complete when plan has more steps");
    }
    @Test void foreignReceiptIsRejectedWithoutObservationSideEffects() {
        TransferReceipt foreign = new TransferReceipt("other@0", 0, STONE, 6, 0, 0, ReceiptState.UNCONFIRMED, Map.of(), 20);
        assertThrows(IllegalArgumentException.class, () -> new TransferReconciler().reconcile(plan(), List.of(foreign), List.of(), 30));
    }
}
