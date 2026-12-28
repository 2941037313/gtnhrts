package com.gtnhrts.rts.autocore.production.lp;

import com.gtnhrts.rts.api.plan.LpOrderState;
import java.util.Objects;

/** Pure tick/arrival policy: confirmed increments only, 4/20/600 tick constants, no cancellation. */
public final class LpArrivalPolicy {
    public static final int QUIET_TICKS = 4, INSUFFICIENT_QUIET_TICKS = 20, TIMEOUT_TICKS = 600, SLOT_COUNT = 27;
    public record Check(boolean ok, long acceptedDelta, int remaining, LpOrderState state, boolean needsReceipt, String code) { }
    public record TickDecision(LpOrderState state, boolean insufficient, String code) { }
    public Check arrival(LpOrderState state, int original, int remaining, long confirmedDelta, boolean receiptConfirmed, boolean inventoryFull) {
        Objects.requireNonNull(state, "state");
        if (original <= 0 || remaining < 0 || remaining > original || confirmedDelta < 0) throw new IllegalArgumentException("arrival bounds");
        if (!receiptConfirmed) return new Check(false, 0L, remaining, state, false, "RTS-EXEC-008");
        if (confirmedDelta == 0L) return new Check(true, 0L, remaining, state, false, "RTS-EXEC-009");
        if (state != LpOrderState.SUBMITTED && state != LpOrderState.AWAITING && state != LpOrderState.PARTIAL)
            return new Check(false, 0L, remaining, state, false, "RTS-RES-011");
        if (confirmedDelta > remaining) return new Check(false, 0L, remaining, state, false, "RTS-RES-017");
        int next = remaining - (int) confirmedDelta;
        LpOrderState nextState = next == 0 ? LpOrderState.FULFILLED : LpOrderState.PARTIAL;
        String code = next == 0 ? "" : inventoryFull ? "RTS-RES-016" : "RTS-EXEC-009";
        return new Check(true, confirmedDelta, next, nextState, true, code);
    }
    public TickDecision tick(LpOrderState state, long nowTick, long submittedTick, long lastProgressTick, int remaining, boolean inventoryFull) {
        Objects.requireNonNull(state, "state");
        if (nowTick < 0L || submittedTick < 0L || lastProgressTick < 0L) throw new IllegalArgumentException("tick");
        if (state == LpOrderState.RECORDED) return new TickDecision(state, false, "RTS-EXEC-023");
        if (state == LpOrderState.FULFILLED || state == LpOrderState.TIMEOUT || state == LpOrderState.STALE)
            return new TickDecision(state, false, state == LpOrderState.TIMEOUT ? "RTS-EXEC-022" : "");
        long anchor = Math.max(submittedTick, lastProgressTick);
        if (remaining > 0 && nowTick >= submittedTick + TIMEOUT_TICKS && nowTick >= anchor + TIMEOUT_TICKS)
            return new TickDecision(LpOrderState.TIMEOUT, nowTick - lastProgressTick >= INSUFFICIENT_QUIET_TICKS, "RTS-EXEC-022");
        LpOrderState next = state;
        if (state == LpOrderState.SUBMITTED && nowTick - submittedTick >= QUIET_TICKS) next = LpOrderState.AWAITING;
        else if (state == LpOrderState.PARTIAL && !inventoryFull && nowTick - lastProgressTick >= QUIET_TICKS) next = LpOrderState.AWAITING;
        boolean insufficient = nowTick - lastProgressTick >= INSUFFICIENT_QUIET_TICKS;
        return new TickDecision(next, insufficient, state == LpOrderState.WINDOW_INTERRUPTED ? "RTS-EXEC-021" : "RTS-EXEC-023");
    }
}
