package com.gtnhrts.rts.api.nav;

import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.Objects;

/** Immutable planning request bound to a generation and a world snapshot. */
public record NavigationRequest(
        String requestId,
        long generation,
        WorldSnapshot snapshot,
        WorldPos start,
        InteractionTarget target,
        MovementPolicy policy) {

    public NavigationRequest {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isEmpty()) {
            throw new IllegalArgumentException("requestId must not be empty");
        }
        if (generation < 0) {
            throw new IllegalArgumentException("generation must be >= 0");
        }
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(policy, "policy");
    }
}
