package com.gtnhrts.rts.test.autocore.production.lp;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.autocore.production.lp.*;
import org.junit.jupiter.api.Test;

final class LpOrderStateTest {
    static LpOrder draft(int count) {
        return new LpOrder("lp_test", "world", "player", "i:5:stone:0:0:", count, new GridPos(1, 2, 3), LpOrderState.RECORDED, 10L, 10L, "order/test.order");
    }
    @Test void recordedBecomesSubmittedThenAwaitingByQuietTickOnly() {
        LpOrderTracker tracker = new LpOrderTracker(draft(10));
        LpOrderTracker.Transition submitted = tracker.markSubmitted(20L);
        assertTrue(submitted.ok()); assertEquals(LpOrderState.SUBMITTED, submitted.order().state()); assertEquals(10, submitted.order().remaining());
        assertFalse(tracker.markSubmitted(21L).ok(), "second submit is rejected");
        assertEquals(LpOrderState.SUBMITTED, tracker.onTick(23L).order().state());
        LpOrderTracker.Transition waiting = tracker.onTick(24L); assertEquals(LpOrderState.AWAITING, waiting.order().state()); assertEquals("RTS-EXEC-023", waiting.code());
    }
    @Test void partialArrivalCountsOnlyConfirmedDeltaAndFullArrivalFulfils() {
        LpOrderTracker tracker = new LpOrderTracker(draft(10)); tracker.markSubmitted(20L); tracker.onTick(24L);
        LpOrderTracker.Transition first = tracker.onArrival(30L, 4L, true, false);
        assertTrue(first.ok()); assertTrue(first.needsReceipt()); assertEquals(6, first.order().remaining()); assertEquals(LpOrderState.PARTIAL, first.order().state()); assertEquals(30L, first.order().lastConfirmedTick());
        assertFalse(tracker.onArrival(31L, 0L, true, false).needsReceipt()); assertEquals(6, tracker.order().remaining());
        assertFalse(tracker.onArrival(32L, 2L, false, false).ok(), "unconfirmed is never counted"); assertEquals(6, tracker.order().remaining());
        assertFalse(tracker.onArrival(33L, 7L, true, false).ok(), "over-arrival is rejected"); assertEquals(6, tracker.order().remaining()); assertEquals("RTS-RES-017", tracker.onArrival(34L, 7L, true, false).code());
        LpOrderTracker.Transition done = tracker.onArrival(35L, 6L, true, false);
        assertTrue(done.ok()); assertEquals(0, done.order().remaining()); assertEquals(LpOrderState.FULFILLED, done.order().state());
        assertFalse(tracker.onArrival(36L, 1L, true, false).ok());
    }
    @Test void fullInventoryPartialIsRetainedAndZeroProgressIsNotASuccess() {
        LpOrderTracker tracker = new LpOrderTracker(draft(10)); tracker.markSubmitted(20L); tracker.onTick(24L);
        LpOrderTracker.Transition partial = tracker.onArrival(30L, 4L, true, true);
        assertEquals(LpOrderState.PARTIAL, partial.order().state()); assertEquals(6, partial.order().remaining()); assertEquals("RTS-RES-016", partial.code());
        assertEquals(LpOrderState.PARTIAL, tracker.onTick(40L).order().state(), "full inventory keeps partial and stops");
        LpOrderTracker zero = new LpOrderTracker(draft(10)); zero.markSubmitted(20L); zero.onTick(24L);
        LpOrderTracker.Transition none = zero.onArrival(30L, 0L, true, false);
        assertEquals(10, none.order().remaining()); assertEquals(LpOrderState.AWAITING, none.order().state()); assertFalse(none.needsReceipt());
    }
    @Test void timeoutAtSixHundredRetainsOrderAndRemainingAndNeverCancels() {
        LpOrderTracker tracker = new LpOrderTracker(draft(10)); tracker.markSubmitted(100L); tracker.onTick(104L);
        assertEquals(LpOrderState.AWAITING, tracker.onTick(699L).order().state());
        LpOrderTracker.Transition timeout = tracker.onTick(700L);
        assertEquals(LpOrderState.TIMEOUT, timeout.order().state()); assertEquals(10, timeout.order().remaining()); assertEquals("RTS-EXEC-022", timeout.code());
        assertTrue(timeout.ok()); assertEquals(LpOrderState.TIMEOUT, tracker.onTick(900L).order().state()); assertEquals(10, tracker.order().remaining());
        assertThrows(IllegalArgumentException.class, () -> LpOrderState.valueOf("CANCELLED"));
    }
    @Test void windowLossInterruptsAndRecoveryReusesSameOrderAndQuantity() {
        LpOrderTracker tracker = new LpOrderTracker(draft(10)); tracker.markSubmitted(100L); tracker.onTick(104L);
        tracker.onArrival(110L, 3L, true, false); String id = tracker.order().orderId();
        LpOrderTracker.Transition lost = tracker.onTableLost(120L);
        assertEquals(LpOrderState.WINDOW_INTERRUPTED, lost.order().state()); assertEquals(7, lost.order().remaining()); assertEquals(id, tracker.order().orderId());
        assertFalse(tracker.recover(false).ok()); assertEquals(LpOrderState.WINDOW_INTERRUPTED, tracker.order().state());
        LpOrderTracker.Transition recovered = tracker.recover(true);
        assertTrue(recovered.ok()); assertEquals(LpOrderState.PARTIAL, recovered.order().state()); assertEquals(7, recovered.order().remaining()); assertEquals(id, recovered.order().orderId()); assertEquals(10, tracker.originalCount());
    }
}
