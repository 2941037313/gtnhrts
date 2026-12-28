package com.gtnhrts.rts.automation.tinkers;

import com.gtnhrts.rts.api.interact.ClickKind;
import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.ClickReceipt;
import com.gtnhrts.rts.api.interact.CloseReason;
import com.gtnhrts.rts.api.interact.CloseReceipt;
import com.gtnhrts.rts.api.interact.InteractionPort;
import com.gtnhrts.rts.api.interact.InteractionSession;
import com.gtnhrts.rts.api.interact.OpenPolicy;
import com.gtnhrts.rts.api.interact.SessionState;
import com.gtnhrts.rts.api.interact.WindowSlot;
import com.gtnhrts.rts.api.interact.WindowSnapshot;
import com.gtnhrts.rts.api.world.Confidence;
import java.util.Objects;

/**
 * The only place P075 talks to a Tinkers workshop window. Every call goes through the frozen C03
 * InteractionPort with OpenPolicy.standard(); nothing here clicks raw slots, opens GUIs or writes
 * item/NBT state directly.
 */
public final class TinkersActions {
    private final InteractionPort port;

    public TinkersActions(InteractionPort port) {
        this.port = Objects.requireNonNull(port, "port");
    }

    /** Opens only a currently usable/observed station; failures yield null (never a silent retry). */
    public InteractionSession open(TinkersStation station) {
        if (station == null || !station.usable()) return null;
        try {
            return port.open(station.target(), OpenPolicy.standard());
        } catch (RuntimeException failure) {
            return null;
        }
    }

    /**
     * Reads and validates the window: fully synced, matching identity, non-zero window id and a
     * trusted observation confidence. A yielded/changed/failed window returns null so callers
     * re-read rather than clicking blindly.
     */
    public WindowSnapshot readSynced(InteractionSession session) {
        if (session == null) return null;
        SessionState sessionState = session.state();
        if (sessionState != SessionState.CONFIRMED) return null;
        WindowSnapshot snapshot;
        try {
            snapshot = port.read(session);
        } catch (RuntimeException failure) {
            return null;
        }
        if (session.state() != SessionState.CONFIRMED) return null;
        if (snapshot == null || !snapshot.fullySynced()) return null;
        if (!snapshot.identity().equals(session.identity())) return null;
        if (snapshot.identity().windowId() <= 0) return null;
        Confidence confidence = snapshot.observation().confidence();
        if (confidence != Confidence.CONFIRMED && confidence != Confidence.OBSERVED) return null;
        return snapshot;
    }

    /** Sends exactly one ClickOp built from the freshly read slot; a receipt is not success. */
    public ClickReceipt click(InteractionSession session, WindowSnapshot snapshot, String opId, int slot,
            ClickKind kind, int button, int expectedCount) {
        if (session == null || snapshot == null || opId == null || opId.isEmpty() || kind == null) return null;
        WindowSlot found = null;
        for (WindowSlot candidate : snapshot.slots()) {
            if (candidate.index() == slot) { found = candidate; break; }
        }
        if (found == null) return null;
        String token = found.count() > 0 ? found.itemToken() : "";
        ClickOp op;
        try {
            op = new ClickOp(opId, snapshot.identity(), slot, kind, button, token, expectedCount);
        } catch (RuntimeException invalid) {
            return null;
        }
        try {
            return port.click(session, op);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    public CloseReceipt close(InteractionSession session, CloseReason reason) {
        if (session == null) return null;
        try {
            return port.close(session, reason);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    public void abortPending(InteractionSession session, String reasonKey) {
        if (session == null) return;
        try {
            port.abortPending(session, reasonKey == null ? "rts.automation.tinkers.reason.aborted" : reasonKey);
        } catch (RuntimeException ignored) {
            // A failed abort leaves the window in the host's hands; the driver still stops (no replay).
        }
    }
}
