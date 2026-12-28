package com.gtnhrts.rts.autocore.production.driver;

import com.gtnhrts.rts.api.plan.*;
import java.util.Objects;

/** Pause never cancels active work; resume never skips a failed or attention row. */
public final class PauseResumePolicy {
    public record Decision(boolean accepted, OrderState nextState, boolean stopNewActions, boolean keepInFlight, String code) { }
    public Decision pause(ProductionOrder order) {
        Objects.requireNonNull(order, "order");
        if (order.state() == OrderState.RUNNING || order.state() == OrderState.WAITING || order.state() == OrderState.READY)
            return new Decision(true, OrderState.PAUSED, true, true, "");
        if (order.state() == OrderState.PAUSED) return new Decision(false, order.state(), true, true, "RTS-EXEC-028");
        return new Decision(false, order.state(), false, true, "RTS-EXEC-030");
    }
    public Decision resume(ProductionOrder order) {
        Objects.requireNonNull(order, "order");
        if (order.state() == OrderState.PAUSED) return new Decision(true, OrderState.RUNNING, false, true, "");
        if (order.state() == OrderState.RECOVERING) return new Decision(true, OrderState.RUNNING, false, true, "");
        if (order.state() == OrderState.NEEDS_ATTENTION) return new Decision(false, order.state(), true, true, "RTS-EXEC-027");
        return new Decision(false, order.state(), false, true, "RTS-EXEC-030");
    }
    public Decision emergencyStop(ProductionOrder order) {
        Objects.requireNonNull(order, "order");
        if (order.state() == OrderState.COMPLETED || order.state() == OrderState.FAILED || order.state() == OrderState.CANCELLED)
            return new Decision(false, order.state(), false, false, "RTS-EXEC-030");
        return new Decision(true, OrderState.NEEDS_ATTENTION, true, true, "RTS-EXEC-027");
    }
}
