package com.gtnhrts.rts.core.control;

import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import java.util.Objects;

/** Immutable result of the last control state-machine call. */
public record ControlTransition(
        ControlOwner fromOwner,
        ControlOwner toOwner,
        PlayerControl.Reason fromReason,
        PlayerControl.Reason toReason,
        ControlCause cause,
        boolean accepted,
        String code,
        long tick,
        long revision,
        boolean leaseChanged) {

    public ControlTransition {
        Objects.requireNonNull(fromOwner, "fromOwner");
        Objects.requireNonNull(toOwner, "toOwner");
        Objects.requireNonNull(fromReason, "fromReason");
        Objects.requireNonNull(toReason, "toReason");
        Objects.requireNonNull(cause, "cause");
        Objects.requireNonNull(code, "code");
        if (tick < 0L || revision < 0L) {
            throw new IllegalArgumentException("tick and revision must be non-negative");
        }
    }
}
