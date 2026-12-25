package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.List;
import java.util.Objects;

/** Immutable ordered plan including skipped existing cells; only non-skipped steps become intents. */
public record WirePlacementPlan(List<WirePlacementStep> steps, List<GridPos> reusedCells,
        List<GridPos> alreadyMatchedCells) {
    public WirePlacementPlan {
        steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
        reusedCells = List.copyOf(Objects.requireNonNull(reusedCells, "reusedCells"));
        alreadyMatchedCells = List.copyOf(Objects.requireNonNull(alreadyMatchedCells, "alreadyMatchedCells"));
    }
    public List<WirePlacementStep> placements() {
        return steps.stream().filter(s -> !s.reused() && !s.alreadyMatched()).toList();
    }
}
