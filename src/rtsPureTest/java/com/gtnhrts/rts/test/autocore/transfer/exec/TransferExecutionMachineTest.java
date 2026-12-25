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

final class TransferExecutionMachineTest {
    private static final ItemKey STONE = ItemKey.of("minecraft:stone", 0, "");
    private static final StorageId CHEST = new StorageId("chest"), PLAYER = new StorageId("player");
    private static final SlotRef CS = new SlotRef(CHEST, 0), PS = new SlotRef(PLAYER, 2);
    private static final WindowIdentity WINDOW = new WindowIdentity(new WorldPos(0, new BlockPos(0, 0, 0)), "vanilla.chest", 7, 1, 63, "layout");
    private static TransferPlan plan(long first, long second) {
        List<TransferStep> steps = new ArrayList<>();
        steps.add(new TransferStep(0, CS, PS, STONE, first, Unit.COUNT, false));
        if (second > 0) steps.add(new TransferStep(1, CS, PS, STONE, second, Unit.COUNT, false));
        return new TransferPlan("plan", new StorageRef(CHEST, "vanilla.chest"), new StorageRef(PLAYER, "player.inventory"),
                TransferPolicy.exactDefault(), steps, 0L);
    }
    private static ClickReceipt click(String id, ClickStatus status, int count, String code, long tick) {
        return new ClickReceipt(id, status, count, WINDOW, new Observation(tick, 1, "unit", com.gtnhrts.rts.api.world.Confidence.OBSERVED), code);
    }
    private static StepObservation before(int step, long source, long dest) {
        return new StepObservation(step, source, source, dest, dest, "", 0, "", 0, List.of(), true, false, 10L, false);
    }
    private static StepObservation after(int step, long sourceBefore, long sourceAfter, long destBefore, long destAfter,
            String cursor, int cursorCount, List<ClickReceipt> receipts, long tick) {
        return new StepObservation(step, sourceBefore, sourceAfter, destBefore, destAfter, "", 0, cursor, cursorCount, receipts, true, false, tick, false);
    }
    private static StepGesture gesture(TransferStep step) {
        return new GesturePlanner().plan(step, before(step.index(), step.amount(), 0), TransferExecPolicy.defaults());
    }
    @Test void twoConfirmedStepsCompleteInOrderWithAppendOnlyReceipts() {
        TransferPlan plan = plan(6, 4); TransferExecutionMachine m = new TransferExecutionMachine(TransferExecPolicy.defaults());
        assertEquals(TransferExecutionMachine.ActionKind.OBSERVE, m.nextAction(plan, 10).kind());
        StepGesture g0 = m.planCurrent(plan, before(0, 6, 0), 10); assertTrue(g0.supported()); assertEquals(TransferExecutionMachine.ActionKind.SEND, m.nextAction(plan, 11).kind());
        TransferReceipt r0 = m.onStepOutcome(plan, g0, after(0, 6, 0, 0, 6, "", 0, List.of(click("plan#0#0", ClickStatus.ACCEPTED, 6, null, 12)), 12), 12);
        assertEquals(ReceiptState.CONFIRMED, r0.state()); assertTrue(m.result().isEmpty()); assertEquals(1, m.currentStepIndex()); assertEquals(TransferRunPhase.READY, m.phase());
        StepGesture g1 = m.planCurrent(plan, before(1, 4, 0), 13);
        TransferReceipt r1 = m.onStepOutcome(plan, g1, after(1, 4, 0, 0, 4, "", 0, List.of(click("plan#1#1", ClickStatus.ACCEPTED, 4, null, 14)), 14), 14);
        assertEquals(ReceiptState.CONFIRMED, r1.state()); TransferResult result = m.result().orElseThrow();
        assertEquals(TransferStatus.COMPLETED, result.status()); assertNull(result.errorCode()); assertEquals("rts.automation.storage.transfer.result.completed", result.messageKey());
        assertEquals(List.of("plan@0", "plan@1"), result.receipts().stream().map(TransferReceipt::receiptId).toList());
        assertEquals(14L, result.observedAtTick()); assertEquals(TransferExecutionMachine.ActionKind.DONE, m.nextAction(plan, 15).kind());
        assertThrows(UnsupportedOperationException.class, () -> m.receipts().add(r1));
        assertThrows(IllegalStateException.class, () -> m.planCurrent(plan, before(1, 4, 0), 16));
    }
    @Test void partialDestinationStopsWithoutAttemptingRemainingSteps() {
        TransferPlan plan = plan(6, 4); TransferExecutionMachine m = new TransferExecutionMachine(TransferExecPolicy.defaults());
        StepGesture g = m.planCurrent(plan, before(0, 6, 0), 10);
        TransferReceipt r = m.onStepOutcome(plan, g, after(0, 6, 4, 0, 2, "", 0, List.of(click("plan#0#0", ClickStatus.ACCEPTED, 6, null, 12)), 12), 12);
        assertEquals(ReceiptState.PARTIAL, r.state()); assertEquals(2, r.confirmedAmount()); assertEquals("RTS-INT-015", r.evidence().get("error_code"));
        TransferResult result = m.result().orElseThrow(); assertEquals(TransferStatus.PARTIAL, result.status()); assertEquals(1, result.receipts().size()); assertEquals("RTS-INT-015", result.errorCode());
        assertEquals(0, m.currentStepIndex());
    }
    @Test void timeoutOrUnknownWithoutMatchingIncrementIsUnconfirmedUncertainAndNotReplayed() {
        for (ClickStatus status : List.of(ClickStatus.TIMEOUT, ClickStatus.UNKNOWN)) {
            TransferPlan plan = plan(6, 0); TransferExecutionMachine m = new TransferExecutionMachine(TransferExecPolicy.defaults());
            StepGesture g = m.planCurrent(plan, before(0, 6, 0), 10);
            TransferReceipt r = m.onStepOutcome(plan, g, after(0, 6, 6, 0, 0, "", 0, List.of(click("plan#0#0", status, 0, "RTS-INT-009", 30)), 30), 30);
            assertEquals(ReceiptState.UNCONFIRMED, r.state()); assertEquals("RTS-INT-009", r.evidence().get("error_code")); assertEquals(0, r.confirmedAmount());
            assertEquals(TransferStatus.UNCERTAIN, m.result().orElseThrow().status()); assertEquals(1, m.receipts().size());
            assertThrows(IllegalStateException.class, () -> m.planCurrent(plan, before(0, 6, 0), 31));
        }
    }
    @Test void lostAmountsAggregateToPartialWithConfirmedOrFailedWithoutConfirmed() {
        TransferPlan p1 = plan(6, 0); TransferExecutionMachine m1 = new TransferExecutionMachine(TransferExecPolicy.defaults());
        StepGesture g1 = m1.planCurrent(p1, before(0, 6, 0), 10);
        TransferReceipt r1 = m1.onStepOutcome(p1, g1, after(0, 6, 0, 0, 2, "", 0, List.of(click("plan#0#0", ClickStatus.ACCEPTED, 6, null, 12)), 12), 12);
        assertEquals(ReceiptState.LOST, r1.state()); assertEquals(2, r1.confirmedAmount()); assertEquals(4, r1.lostAmount());
        assertEquals(TransferStatus.PARTIAL, m1.result().orElseThrow().status()); assertEquals("RTS-RES-012", m1.result().orElseThrow().errorCode());
        TransferPlan p2 = plan(6, 0); TransferExecutionMachine m2 = new TransferExecutionMachine(TransferExecPolicy.defaults());
        StepGesture g2 = m2.planCurrent(p2, before(0, 6, 0), 10);
        TransferReceipt r2 = m2.onStepOutcome(p2, g2, after(0, 6, 0, 0, 0, "", 0, List.of(click("plan#0#0", ClickStatus.ACCEPTED, 6, null, 12)), 12), 12);
        assertEquals(ReceiptState.LOST, r2.state()); assertEquals(0, r2.confirmedAmount()); assertEquals(6, r2.lostAmount());
        assertEquals(TransferStatus.FAILED, m2.result().orElseThrow().status()); assertEquals("RTS-RES-012", m2.result().orElseThrow().errorCode());
    }
    @Test void pickupWithoutAnyLegalPlacementLeavesCursorAndSealsUnconfirmedInt010() {
        TransferPlan plan = plan(6, 0); TransferExecutionMachine m = new TransferExecutionMachine(TransferExecPolicy.defaults());
        StepGesture g = m.planCurrent(plan, before(0, 6, 0), 10);
        TransferReceipt r = m.onStepOutcome(plan, g, after(0, 6, 0, 0, 2, STONE.canonical(), 2, List.of(click("plan#0#0", ClickStatus.ACCEPTED, 6, null, 12)), 12), 12);
        assertEquals(ReceiptState.UNCONFIRMED, r.state()); assertEquals("RTS-INT-010", r.evidence().get("error_code")); assertEquals(TransferStatus.UNCERTAIN, m.result().orElseThrow().status());
        assertEquals("2", r.evidence().get("cursor_after_count"));
    }
    @Test void cancelBeforeNextStepKeepsConfirmedReceiptAndMarksCurrentCancelledPartial() {
        TransferPlan plan = plan(6, 4); TransferExecutionMachine m = new TransferExecutionMachine(TransferExecPolicy.defaults());
        StepGesture g = m.planCurrent(plan, before(0, 6, 0), 10);
        m.onStepOutcome(plan, g, after(0, 6, 0, 0, 6, "", 0, List.of(click("plan#0#0", ClickStatus.ACCEPTED, 6, null, 12)), 12), 12);
        TransferResult result = m.cancel(plan, 20);
        assertEquals(TransferStatus.PARTIAL, result.status()); assertEquals(2, result.receipts().size());
        assertEquals(ReceiptState.CONFIRMED, result.receipts().get(0).state()); assertEquals(ReceiptState.CANCELLED, result.receipts().get(1).state());
        assertEquals("RTS-INT-017", result.errorCode()); assertEquals(TransferRunPhase.CLOSING, m.phase());
        assertSame(result, m.cancel(plan, 21)); assertEquals(2, m.receipts().size(), "terminal cancel is idempotent");
    }
    @Test void cancelWithGestureInFlightIsUnconfirmedNeverSuccessAndLostWindowAfterSendIsUnconfirmed() {
        TransferPlan plan = plan(6, 0); TransferExecutionMachine m = new TransferExecutionMachine(TransferExecPolicy.defaults());
        m.planCurrent(plan, before(0, 6, 0), 10);
        TransferResult cancelled = m.cancel(plan, 11);
        assertEquals(TransferStatus.UNCERTAIN, cancelled.status()); assertEquals(ReceiptState.UNCONFIRMED, cancelled.receipts().get(0).state());
        TransferExecutionMachine lost = new TransferExecutionMachine(TransferExecPolicy.defaults());
        StepGesture g = lost.planCurrent(plan, before(0, 6, 0), 10);
        StepObservation gone = new StepObservation(0, 6, 6, 0, 0, "", 0, "", 0, List.of(click("plan#0#0", ClickStatus.UNKNOWN, 0, "RTS-INT-009", 12)), false, true, 12, false);
        TransferReceipt r = lost.onStepOutcome(plan, g, gone, 12);
        assertEquals(ReceiptState.UNCONFIRMED, r.state()); assertEquals("RTS-INT-006", r.evidence().get("error_code")); assertEquals(TransferStatus.UNCERTAIN, lost.result().orElseThrow().status());
    }
    @Test void rejectCurrentSealsCancelledAndRejectsInvalidStepShapes() {
        TransferPlan plan = plan(6, 0); TransferExecutionMachine m = new TransferExecutionMachine(TransferExecPolicy.defaults());
        TransferReceipt r = m.rejectCurrent(plan, "RTS-RES-017", before(0, 5, 0), 10);
        assertEquals(ReceiptState.CANCELLED, r.state()); assertEquals("RTS-RES-017", r.evidence().get("error_code")); assertEquals(TransferStatus.CANCELLED, m.result().orElseThrow().status());
        assertThrows(IllegalArgumentException.class, () -> new TransferExecutionMachine(TransferExecPolicy.defaults()).planCurrent(plan, before(1, 6, 0), 10));
    }
}
