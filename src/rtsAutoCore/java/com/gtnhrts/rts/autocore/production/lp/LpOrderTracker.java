package com.gtnhrts.rts.autocore.production.lp;

import com.gtnhrts.rts.api.plan.*;
import java.util.Objects;

/** Single-order pure reducer. It has no cancel/delete/resend operation and never invents a CANCELLED state. */
public final class LpOrderTracker {
    public record Transition(boolean ok, LpOrder order, String code, boolean needsReceipt, boolean grounded) { }
    private final int original;
    private LpOrder order;
    private long submittedAtTick, lastProgressTick;
    private boolean blockedFull;
    private final LpArrivalPolicy policy = new LpArrivalPolicy();
    public LpOrderTracker(LpOrder order) {
        this.order = Objects.requireNonNull(order, "order"); this.original = order.remaining();
        this.submittedAtTick = Math.max(order.createdAtTick(), order.lastConfirmedTick());
        this.lastProgressTick = order.lastConfirmedTick();
    }
    public LpOrder order() { return order; }
    public int originalCount() { return original; }
    public long submittedAtTick() { return submittedAtTick; }
    public long lastProgressTick() { return lastProgressTick; }
    private Transition no(boolean ok, String code) { return new Transition(ok, order, code, false, false); }
    public Transition markSubmitted(long tick) {
        if (tick < 0L) throw new IllegalArgumentException("tick");
        if (order.state() != LpOrderState.RECORDED || tick < order.createdAtTick()) return no(false, "RTS-EXEC-030");
        order = new LpOrder(order.orderId(), order.worldKey(), order.playerKey(), order.itemKey(), order.remaining(), order.tablePos(),
                LpOrderState.SUBMITTED, order.createdAtTick(), order.lastConfirmedTick(), order.orderFileRef());
        submittedAtTick = tick; lastProgressTick = Math.max(lastProgressTick, order.lastConfirmedTick());
        return new Transition(true, order, "", false, true);
    }
    public Transition onTick(long tick) {
        if (tick < 0L) throw new IllegalArgumentException("tick");
        LpArrivalPolicy.TickDecision d = policy.tick(order.state(), tick, submittedAtTick, lastProgressTick, order.remaining(), blockedFull);
        boolean changed = d.state() != order.state();
        if (changed) order = new LpOrder(order.orderId(), order.worldKey(), order.playerKey(), order.itemKey(), order.remaining(), order.tablePos(),
                d.state(), order.createdAtTick(), order.lastConfirmedTick(), order.orderFileRef());
        return new Transition(d.state() != LpOrderState.STALE || order.state() != LpOrderState.STALE, order, d.code(), false, changed);
    }
    public Transition onArrival(long tick, long confirmedDelta, boolean receiptConfirmed, boolean inventoryFull) {
        if (tick < 0L) throw new IllegalArgumentException("tick");
        LpArrivalPolicy.Check c = policy.arrival(order.state(), original, order.remaining(), confirmedDelta, receiptConfirmed, inventoryFull);
        if (!c.ok() || !c.needsReceipt()) return new Transition(c.ok(), order, c.code(), false, false);
        blockedFull = inventoryFull && c.remaining() > 0;
        order = new LpOrder(order.orderId(), order.worldKey(), order.playerKey(), order.itemKey(), c.remaining(), order.tablePos(),
                c.state(), order.createdAtTick(), Math.max(tick, order.lastConfirmedTick()), order.orderFileRef());
        lastProgressTick = Math.max(lastProgressTick, tick);
        return new Transition(true, order, c.code(), true, true);
    }
    public Transition onTableLost(long tick) {
        if (tick < 0L) throw new IllegalArgumentException("tick");
        if (order.state() == LpOrderState.FULFILLED || order.state() == LpOrderState.TIMEOUT || order.state() == LpOrderState.STALE)
            return no(true, "");
        if (order.state() == LpOrderState.RECORDED) return no(true, "RTS-EXEC-021");
        if (order.state() == LpOrderState.WINDOW_INTERRUPTED) return no(true, "RTS-EXEC-021");
        order = new LpOrder(order.orderId(), order.worldKey(), order.playerKey(), order.itemKey(), order.remaining(), order.tablePos(),
                LpOrderState.WINDOW_INTERRUPTED, order.createdAtTick(), order.lastConfirmedTick(), order.orderFileRef());
        return new Transition(true, order, "RTS-EXEC-021", false, true);
    }
    /** Resuming a window-interrupted order keeps the original count, remaining and order id. */
    public Transition recover(boolean environmentAllowed) {
        if (!environmentAllowed) return no(false, "RTS-EXEC-021");
        if (order.state() != LpOrderState.WINDOW_INTERRUPTED) return no(true, "");
        LpOrderState restored = order.remaining() == original ? LpOrderState.AWAITING : LpOrderState.PARTIAL;
        order = new LpOrder(order.orderId(), order.worldKey(), order.playerKey(), order.itemKey(), order.remaining(), order.tablePos(),
                restored, order.createdAtTick(), order.lastConfirmedTick(), order.orderFileRef());
        return new Transition(true, order, "", false, true);
    }
}
