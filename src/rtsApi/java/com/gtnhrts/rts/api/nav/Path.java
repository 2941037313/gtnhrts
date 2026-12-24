package com.gtnhrts.rts.api.nav;

import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.world.Observation;
import java.util.List;
import java.util.Objects;

/**
 * Immutable path snapshot. standingSpot is null when no valid standing position exists and
 * diagnosticCode is null/empty on success.
 */
public record Path(
        String pathId,
        long generation,
        long worldRevision,
        NavigationStatus status,
        List<PathNode> nodes,
        StandingSpot standingSpot,
        InteractionTarget target,
        Observation observation,
        String diagnosticCode) {

    public Path {
        Objects.requireNonNull(pathId, "pathId");
        if (pathId.isEmpty()) {
            throw new IllegalArgumentException("pathId must not be empty");
        }
        if (generation < 0) {
            throw new IllegalArgumentException("generation must be >= 0");
        }
        if (worldRevision < 0) {
            throw new IllegalArgumentException("worldRevision must be >= 0");
        }
        Objects.requireNonNull(status, "status");
        nodes = List.copyOf(Objects.requireNonNull(nodes, "nodes"));
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(observation, "observation");
    }
}
