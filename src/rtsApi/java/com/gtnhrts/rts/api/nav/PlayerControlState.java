package com.gtnhrts.rts.api.nav;

import java.util.Objects;

/** Immutable control state; a lease may be present only while owner is AUTO. */
public record PlayerControlState(
        ControlOwner owner,
        PlayerControl.Reason reason,
        long sinceTick,
        long revision,
        ControlLease lease) {

    public PlayerControlState {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(reason, "reason");
        if (sinceTick < 0) {
            throw new IllegalArgumentException("sinceTick must be >= 0");
        }
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        if (owner != ControlOwner.AUTO && lease != null) {
            throw new IllegalArgumentException("lease is only valid while owner is AUTO");
        }
    }
}
