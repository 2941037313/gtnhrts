package com.gtnhrts.rts.automation.production.lp;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.plan.LpOrder;
import com.gtnhrts.rts.api.plan.LpOrderState;
import java.util.List;
import org.junit.jupiter.api.Test;

final class LpOrderRecoveryTest {
    private static LpArrivalVerifier.Observation arrival(long tick, long drop, boolean full) {
        return new LpArrivalVerifier.Observation(tick, drop, drop, drop, true, full);
    }
    private LpOrder submitted(LpHarness h, String id, String ref) {
        LpOrder order = h.port.submit(LpHarness.draft(id, 10, ref));
        assertEquals(LpOrderState.SUBMITTED, order.state()); return order;
    }
    @Test void quietTickAdvancesAwaitingAndConfirmedArrivalOnlyCountsReceipts() {
        LpHarness h = new LpHarness(); submitted(h, "lp_arrive", "order/arrive");
        h.clock[0] = 13; assertEquals(LpOrderState.SUBMITTED, h.port.poll("lp_arrive").state());
        h.clock[0] = 14; assertEquals(LpOrderState.AWAITING, h.port.poll("lp_arrive").state());
        h.clock[0] = 30; h.arrivals.add(arrival(30, 4, false)); LpOrder partial = h.port.poll("lp_arrive");
        assertEquals(LpOrderState.PARTIAL, partial.state()); assertEquals(6, partial.remaining()); assertEquals(30, partial.lastConfirmedTick());
        assertEquals(1, h.confirmCalls); assertEquals(1, h.transportCalls);
        h.clock[0] = 31; h.arrivals.add(new LpArrivalVerifier.Observation(31, 0, 0, 0, true, false)); assertEquals(6, h.port.poll("lp_arrive").remaining());
        assertEquals(1, h.confirmCalls, "zero delta never creates a receipt");
        h.clock[0] = 35; assertEquals(LpOrderState.AWAITING, h.port.poll("lp_arrive").state());
        h.clock[0] = 40; h.arrivals.add(arrival(40, 6, false)); LpOrder done = h.port.poll("lp_arrive");
        assertEquals(LpOrderState.FULFILLED, done.state()); assertEquals(0, done.remaining()); assertEquals(2, h.confirmCalls); assertEquals(1, h.transportCalls);
        assertEquals(LpOrderState.FULFILLED, h.port.poll("lp_arrive").state()); assertEquals(1, h.transportCalls);
    }
    @Test void unconfirmedOrShortObservedDeltasDoNotDeductOrMarkSuccess() {
        LpHarness h = new LpHarness(); submitted(h, "lp_unconfirmed", "order/u");
        h.clock[0] = 14; h.port.poll("lp_unconfirmed");
        h.clock[0] = 20; h.arrivals.add(new LpArrivalVerifier.Observation(20, 4, 4, 4, false, false));
        LpOrder unchanged = h.port.poll("lp_unconfirmed"); assertEquals(LpOrderState.AWAITING, unchanged.state()); assertEquals(10, unchanged.remaining()); assertEquals(0, h.confirmCalls);
        h.clock[0] = 24; h.arrivals.add(arrival(24, 4, false)); LpOrder partial = h.port.poll("lp_unconfirmed");
        assertEquals(6, partial.remaining()); assertEquals(1, h.confirmCalls); assertEquals(1, h.transportCalls);
    }
    @Test void fullInventoryStopsAtPartialWithoutReplayOrResend() {
        LpHarness h = new LpHarness(); submitted(h, "lp_full", "order/full");
        h.clock[0] = 14; h.port.poll("lp_full");
        h.clock[0] = 30; h.arrivals.add(arrival(30, 4, true)); LpOrder partial = h.port.poll("lp_full");
        assertEquals(LpOrderState.PARTIAL, partial.state()); assertEquals(6, partial.remaining());
        h.clock[0] = 35; assertEquals(LpOrderState.PARTIAL, h.port.poll("lp_full").state());
        h.clock[0] = 50; assertEquals(LpOrderState.PARTIAL, h.port.poll("lp_full").state());
        assertEquals(1, h.transportCalls); assertEquals(1, h.confirmCalls); assertEquals(6, h.port.find("lp_full").orElseThrow().remaining());
    }
    @Test void windowLossInterruptsThenReentryRecoversOriginalOrderWithoutResendOrDoubleReserve() {
        LpHarness h = new LpHarness(); submitted(h, "lp_window", "order/window");
        h.clock[0] = 14; h.port.poll("lp_window");
        h.tableOk = false; h.clock[0] = 20; LpOrder interrupted = h.port.poll("lp_window");
        assertEquals(LpOrderState.WINDOW_INTERRUPTED, interrupted.state()); assertEquals(10, interrupted.remaining()); assertEquals("RTS-EXEC-021", h.port.lastCode());
        String fileBefore = h.files.get("order/window"); h.tableOk = true; h.clock[0] = 25;
        LpOrder resumed = h.port.poll("lp_window");
        assertEquals(LpOrderState.AWAITING, resumed.state()); assertEquals("lp_window", resumed.orderId()); assertEquals(10, resumed.remaining());
        assertEquals(fileBefore, h.files.get("order/window")); assertEquals(1, h.transportCalls); assertEquals(1, h.reserveCalls); assertEquals(0, h.confirmCalls);
    }
    @Test void sixHundredTickTimeoutRetainsFileAndRemainingAndNeverResendsOldOrder() {
        LpHarness h = new LpHarness(); submitted(h, "lp_timeout", "order/timeout");
        String content = h.files.get("order/timeout"); h.clock[0] = 609; assertEquals(LpOrderState.AWAITING, h.port.poll("lp_timeout").state());
        h.clock[0] = 610; LpOrder timed = h.port.poll("lp_timeout");
        assertEquals(LpOrderState.TIMEOUT, timed.state()); assertEquals(10, timed.remaining()); assertEquals("RTS-EXEC-022", h.port.lastCode());
        assertEquals(content, h.files.get("order/timeout")); assertEquals(1, h.transportCalls); assertEquals(1, h.reserveCalls);
        h.clock[0] = 611; assertEquals(LpOrderState.TIMEOUT, h.port.poll("lp_timeout").state()); assertEquals(1, h.transportCalls);
        LpOrder next = h.port.submit(LpHarness.draft("lp_next", 3, "order/next"));
        assertEquals(LpOrderState.SUBMITTED, next.state()); assertEquals(2, h.transportCalls); assertTrue(h.files.containsKey("order/timeout"), "timeout file is never deleted");
    }
    @Test void arrivalOrderAndFileAreNeutralPortsOnlyNoDirectLpNetworkTypesInPortSource() throws Exception {
        LpHarness h = new LpHarness(); submitted(h, "lp_shape", "order/shape");
        h.clock[0] = 14; h.port.poll("lp_shape");
        assertEquals(1, h.transportCalls); assertEquals(1, h.files.size());
        for (var method : LpRequestPort.class.getDeclaredMethods()) assertFalse(method.getName().matches("cancel|delete|remove|resend|replay|resubmit"), method.getName());
        for (var field : LpRequestPort.class.getDeclaredFields()) assertFalse(field.getType().getName().startsWith("logisticspipes"), field.getName());
        assertEquals(1, h.callOrder.stream().filter(s -> s.equals("file")).count()); assertEquals(1, h.callOrder.stream().filter(s -> s.equals("transport")).count());
        assertEquals(List.of("file", "transport"), h.callOrder.subList(0, 2));
    }
}
