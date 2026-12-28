package com.gtnhrts.rts.autocore.production.lp;

import com.gtnhrts.rts.api.plan.*;
import java.util.*;

/** Cancellation/pause/emergency only stops new actions; the in-flight order and its file are retained. */
public final class LpNoCancelPolicy {
    public record Decision(boolean newActionsStopped, boolean orderRetained, boolean needsAttention, String code, LpOrderState unchanged) { }
    public static final String ORDER_OUTSTANDING = "RTS-EXEC-023";
    public Decision onStopRequest(LpOrder order) {
        Objects.requireNonNull(order, "order");
        boolean outstanding = order.state() == LpOrderState.RECORDED || order.state() == LpOrderState.SUBMITTED
                || order.state() == LpOrderState.AWAITING || order.state() == LpOrderState.PARTIAL || order.state() == LpOrderState.WINDOW_INTERRUPTED;
        boolean attention = order.state() == LpOrderState.SUBMITTED || order.state() == LpOrderState.AWAITING
                || order.state() == LpOrderState.PARTIAL || order.state() == LpOrderState.WINDOW_INTERRUPTED;
        return new Decision(true, true, attention, outstanding ? ORDER_OUTSTANDING : "", order.state());
    }
    public List<LpOrderState> states() { return List.of(LpOrderState.values()); }
    public boolean canCancelOrder() { return false; }
}
