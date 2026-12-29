package com.gtnhrts.rts.automation.step1.order;

import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.ClickReceipt;
import com.gtnhrts.rts.api.interact.CloseReason;
import com.gtnhrts.rts.api.interact.CloseReceipt;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.interact.WindowSnapshot;

/**
 * W5 controlled workbench-window seam used by {@link CraftOrderDriver}. The production
 * implementation ({@link WindowCraftWorkbenchPort}) delegates every world operation and every
 * receipt to W1a's {@code WindowExecutor}; tests inject a deterministic fake. Implementations
 * never write the world directly and never replay a click or open attempt.
 */
public interface CraftWorkbenchPort {

    /** Coarse state of the single workbench session owned by one craft order. */
    enum State {
        /** No session has been opened. */
        NONE,
        /** Open request sent; waiting for the server window to be confirmed. */
        OPENING,
        /** Window confirmed and owned by automation. */
        CONFIRMED,
        /** Open/confirm failed; nothing is owned. */
        FAILED,
        /** Window was yielded/aborted; automation no longer owns it. */
        YIELDED,
        /** Window was closed after an owned close. */
        CLOSED,
        /** Confirmed session disappeared underneath the driver. */
        LOST
    }

    record OpenResult(State state, String code) {
        public OpenResult {
            state = state == null ? State.NONE : state;
            code = code == null ? "" : code;
        }
    }

    /** Starts opening one target; non-blocking. Any previous closed session is discarded. */
    OpenResult open(InteractionTarget target, long openSeq);

    /** Current session state without touching the world. */
    State state();

    /** Advances the open handshake and pending click receipts; returns the current state. */
    State poll(long tick);

    /** Latest read-only window snapshot; may be stale or empty-slot when not confirmed. */
    WindowSnapshot read();

    /**
     * Sends exactly one click through the window executor and returns its current receipt. The
     * returned receipt may still be provisional; callers wait for {@link #finalReceipt(String)}.
     */
    ClickReceipt click(ClickOp op);

    /**
     * Final (settled) receipt for {@code opId}, or {@code null} while the op is unknown, absent or
     * still provisional. A provisional UNKNOWN is never returned as final.
     */
    ClickReceipt finalReceipt(String opId);

    /** Requests an owned close when the cursor is empty; returns the close receipt. */
    CloseReceipt close(CloseReason reason);

    /** Non-clicking yield/abort for pause or world exit. */
    void abortPending(String reason);

    /** True while this port owns an opening or confirmed window. */
    boolean windowOpen();

    /** Confirmed identity, or null when no window is confirmed. */
    WindowIdentity identity();

    /** Stable session id text for evidence, empty when no session exists. */
    String sessionId();
}
