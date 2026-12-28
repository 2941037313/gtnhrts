package com.gtnhrts.rts.autocore.production.driver;

import com.gtnhrts.rts.api.plan.OrderState;
import java.util.Objects;

/** Restart/recovery formula; persisted confirmed receipts are the only progress fact. */
public final class RecoveryPlanner {
    public record Recovery(OrderState state, int remaining, boolean needsAttention, boolean replan, boolean replayAllowed, String code) { }
    public Recovery plan(OrderState persisted, int originalCount, long baselineObserved, long currentObserved, int confirmedProduced,
            boolean unconfirmedInFlight, boolean pausedByUser, long tick) {
        Objects.requireNonNull(persisted, "persisted");
        if (tick < 0L || originalCount < 0 || baselineObserved < 0 || currentObserved < 0 || confirmedProduced < 0) throw new IllegalArgumentException("recovery bounds");
        long delta = Math.max(0L, currentObserved - baselineObserved);
        int remaining = (int) Math.max(0L, Math.min(originalCount, originalCount - Math.min(originalCount, delta)));
        if (unconfirmedInFlight) return new Recovery(OrderState.NEEDS_ATTENTION, remaining, true, false, false, "RTS-EXEC-027");
        if (persisted == OrderState.COMPLETED || persisted == OrderState.FAILED || persisted == OrderState.CANCELLED)
            return new Recovery(persisted, persisted == OrderState.COMPLETED ? 0 : remaining, false, false, false, "");
        if (persisted == OrderState.PAUSED || pausedByUser) return new Recovery(OrderState.PAUSED, remaining, false, false, false, "");
        return new Recovery(OrderState.RECOVERING, remaining, false, true, false, "");
    }
    public int remaining(int originalCount, long baselineObserved, long currentObserved) {
        if (originalCount < 0 || baselineObserved < 0 || currentObserved < 0) throw new IllegalArgumentException("remaining bounds");
        return (int) Math.max(0L, originalCount - Math.min(originalCount, Math.max(0L, currentObserved - baselineObserved)));
    }
}
