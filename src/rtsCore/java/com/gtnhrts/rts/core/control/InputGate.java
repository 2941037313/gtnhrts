package com.gtnhrts.rts.core.control;

import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.PlayerControlState;
import java.util.Objects;

/** Pure fail-closed decision for sending synthetic input to the world. */
public final class InputGate {

    private InputGate() {}

    public static InputGateDecision evaluate(PlayerControlState state, InputOwner inputOwner, long worldRevision) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(inputOwner, "inputOwner");
        if (state.owner() != ControlOwner.AUTO) {
            return InputGateDecision.NOT_AUTO;
        }
        if (state.lease() == null) {
            return InputGateDecision.NO_LEASE;
        }
        if (inputOwner != InputOwner.WORLD) {
            return InputGateDecision.INPUT_NOT_WORLD;
        }
        if (state.lease().worldRevision() != worldRevision) {
            return InputGateDecision.LEASE_STALE;
        }
        return InputGateDecision.ALLOWED;
    }

    public static boolean allowed(PlayerControlState state, InputOwner inputOwner, long worldRevision) {
        return evaluate(state, inputOwner, worldRevision) == InputGateDecision.ALLOWED;
    }
}
