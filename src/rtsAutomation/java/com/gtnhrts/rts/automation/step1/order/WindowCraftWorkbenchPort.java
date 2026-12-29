package com.gtnhrts.rts.automation.step1.order;

import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.ClickReceipt;
import com.gtnhrts.rts.api.interact.CloseReason;
import com.gtnhrts.rts.api.interact.CloseReceipt;
import com.gtnhrts.rts.api.interact.InteractionSession;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.interact.OpenPolicy;
import com.gtnhrts.rts.api.interact.SessionState;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.interact.WindowSnapshot;
import com.gtnhrts.rts.automation.interact.window.WindowExecutor;
import com.gtnhrts.rts.automation.interact.window.WindowSessionRecord;
import java.util.Objects;

/**
 * Production {@link CraftWorkbenchPort} over W1a's {@link WindowExecutor}. Every open, read, click,
 * receipt, close and yield goes through the executor; this class holds no Minecraft references and
 * never invents a receipt. Final receipts are read from the executor's own receipt record (a
 * provisional UNKNOWN is not final).
 */
public final class WindowCraftWorkbenchPort implements CraftWorkbenchPort {

    private final WindowExecutor windows;
    private InteractionSession session;
    private long lastOpenSeq = -1L;
    private long tick;

    public WindowCraftWorkbenchPort(WindowExecutor windows) {
        this.windows = Objects.requireNonNull(windows, "windows");
    }

    public WindowExecutor executor() {
        return windows;
    }

    @Override
    public OpenResult open(InteractionTarget target, long openSeq) {
        Objects.requireNonNull(target, "target");
        InteractionSession opened;
        try {
            opened = windows.open(target, OpenPolicy.standard());
        } catch (RuntimeException unavailable) {
            session = null;
            return new OpenResult(State.FAILED, "RTS-INT-001");
        }
        session = opened;
        lastOpenSeq = openSeq;
        if (opened == null) {
            return new OpenResult(State.FAILED, "RTS-INT-001");
        }
        State state = map(opened.state());
        return new OpenResult(state, state == State.FAILED ? "RTS-INT-001" : "");
    }

    @Override
    public State state() {
        if (session == null) return State.NONE;
        State mapped = map(session.state());
        if (mapped == State.CONFIRMED && !windows.owns(session)) {
            return State.LOST;
        }
        return mapped;
    }

    @Override
    public State poll(long tick) {
        this.tick = Math.max(0L, tick);
        if (session == null) return State.NONE;
        try {
            windows.poll(this.tick);
        } catch (RuntimeException unavailable) {
            // The executor keeps its own failure state; the caller observes it through state().
        }
        return state();
    }

    @Override
    public WindowSnapshot read() {
        if (session == null) return null;
        try {
            return windows.read(session);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    @Override
    public ClickReceipt click(ClickOp op) {
        Objects.requireNonNull(op, "op");
        if (session == null) {
            throw new IllegalStateException("no workbench session");
        }
        return windows.click(session, op);
    }

    @Override
    public ClickReceipt finalReceipt(String opId) {
        if (session == null || opId == null || opId.isEmpty()) return null;
        try {
            WindowExecutor.ReceiptPhase phase = windows.receiptPhase(session, opId);
            if (phase != WindowExecutor.ReceiptPhase.FINAL) return null;
            if (session instanceof WindowSessionRecord record) {
                ClickReceipt receipt = record.receiptByOpId().get(opId);
                if (receipt == null || record.isProvisional(opId)) return null;
                return receipt;
            }
            return null;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    @Override
    public CloseReceipt close(CloseReason reason) {
        Objects.requireNonNull(reason, "reason");
        if (session == null) {
            throw new IllegalStateException("no workbench session");
        }
        return windows.close(session, reason);
    }

    @Override
    public void abortPending(String reason) {
        if (session == null) return;
        try {
            windows.abortPending(session, reason == null ? "player_takeover" : reason);
        } catch (RuntimeException ignored) {
            // Yield is best-effort and never sends a click.
        }
    }

    @Override
    public boolean windowOpen() {
        State state = state();
        return state == State.OPENING || state == State.CONFIRMED;
    }

    @Override
    public WindowIdentity identity() {
        if (session == null || session.state() != SessionState.CONFIRMED) return null;
        return session.identity();
    }

    @Override
    public String sessionId() {
        if (session == null) return "";
        String id = session.sessionId();
        return id == null ? "" : id;
    }

    /** Diagnostics only: the open sequence chosen by the driver for the current session. */
    public long lastOpenSeq() {
        return lastOpenSeq;
    }

    /** Poll tick last supplied by the driver. */
    public long tick() {
        return tick;
    }

    private static State map(SessionState state) {
        if (state == null) return State.NONE;
        return switch (state) {
            case OPENING -> State.OPENING;
            case CONFIRMED -> State.CONFIRMED;
            case CLOSING -> State.CONFIRMED;
            case CLOSED -> State.CLOSED;
            case YIELDED -> State.YIELDED;
            case FAILED -> State.FAILED;
        };
    }
}
