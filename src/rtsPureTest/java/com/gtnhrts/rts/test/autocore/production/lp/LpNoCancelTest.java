package com.gtnhrts.rts.test.autocore.production.lp;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.autocore.production.lp.*;
import java.lang.reflect.Method;
import java.util.*;
import org.junit.jupiter.api.Test;

final class LpNoCancelTest {
    private LpNoCancelPolicy policy = new LpNoCancelPolicy();
    @Test void stateSetHasNoCancelledAndPolicyCannotCancelAnOrder() {
        assertTrue(Arrays.stream(LpOrderState.values()).noneMatch(s -> s.name().contains("CANCEL")));
        assertFalse(policy.canCancelOrder()); assertTrue(policy.states().stream().noneMatch(s -> s.name().contains("CANCEL")));
        for (Method m : LpOrderTracker.class.getDeclaredMethods()) assertFalse(m.getName().matches("cancel|delete|remove|resend|replay|resubmit"), m.getName());
    }
    @Test void stopRequestOnlyPreventsNewActionsAndRetainsAwaitingOrPartialOrder() {
        for (LpOrderState state : List.of(LpOrderState.AWAITING, LpOrderState.PARTIAL)) {
            LpOrder order = new LpOrder("lp_a", "w", "p", "i:1:x:0:0:", 6, new com.gtnhrts.rts.api.blueprint.GridPos(0, 0, 0), state, 1, 2, "f.order");
            LpNoCancelPolicy.Decision d = policy.onStopRequest(order);
            assertTrue(d.newActionsStopped()); assertTrue(d.orderRetained()); assertTrue(d.needsAttention());
            assertEquals("RTS-EXEC-023", d.code()); assertEquals(state, d.unchanged()); assertEquals(6, order.remaining()); assertEquals(LpOrderState.AWAITING == state ? "AWAITING" : "PARTIAL", order.state().name());
        }
    }
    @Test void terminalOrUnsolvedOrderCancellationNeverDeletesOrFakesNewSuccess() {
        for (LpOrderState state : List.of(LpOrderState.FULFILLED, LpOrderState.TIMEOUT, LpOrderState.STALE)) {
            LpOrder order = new LpOrder("lp_t", "w", "p", "i:1:x:0:0:", state == LpOrderState.FULFILLED ? 0 : 6, new com.gtnhrts.rts.api.blueprint.GridPos(0, 0, 0), state, 1, 2, "f.order");
            LpNoCancelPolicy.Decision d = policy.onStopRequest(order);
            assertTrue(d.newActionsStopped()); assertTrue(d.orderRetained()); assertFalse(d.needsAttention()); assertEquals("", d.code()); assertEquals(state, d.unchanged());
        }
    }
    @Test void noCancelPolicyDoesNotMutateOrResendAndUnknownNullRejected() {
        assertThrows(NullPointerException.class, () -> policy.onStopRequest(null));
        LpOrder order = new LpOrder("lp_a", "w", "p", "i:1:x:0:0:", 6, new com.gtnhrts.rts.api.blueprint.GridPos(0, 0, 0), LpOrderState.SUBMITTED, 1, 2, "f.order");
        var before = order.toString(); policy.onStopRequest(order); assertEquals(before, order.toString()); assertEquals(6, order.remaining());
    }
}
