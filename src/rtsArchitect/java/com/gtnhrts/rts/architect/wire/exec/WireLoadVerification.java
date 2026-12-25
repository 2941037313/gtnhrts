package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.api.wire.LoadState;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Map;
import java.util.Objects;

/** Explicit per-cell load evidence status; empty/missing states never mean VERIFIED. */
public record WireLoadVerification(Map<GridPos, LoadState> states, boolean loadVerified, String evidence) {
    public WireLoadVerification {
        states = Map.copyOf(Objects.requireNonNull(states, "states"));
        for (LoadState state : states.values()) Objects.requireNonNull(state, "load state");
        evidence = evidence == null ? "" : evidence;
        if (loadVerified) {
            if (states.isEmpty()) throw new IllegalArgumentException("empty load verification cannot be verified");
            for (LoadState state : states.values()) {
                if (state != LoadState.VERIFIED) throw new IllegalArgumentException("unverified cell present");
            }
        }
    }
}
