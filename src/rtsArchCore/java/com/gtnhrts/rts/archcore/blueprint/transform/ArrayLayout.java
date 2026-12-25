package com.gtnhrts.rts.archcore.blueprint.transform;

import com.gtnhrts.rts.api.blueprint.ArraySpec;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Deterministic array expansion. When valid, uniquePlacements has exactly one entry per target
 * world cell and controllerWorlds has length copies. Invalid results never expose executable
 * uniquePlacements; placements may remain diagnostic only. Coordinate fields may be null when invalid.
 */
public record ArrayLayout(TransformedBlueprint transformed, GridPos anchorCell, GridPos targetOrigin,
        GridPos targetMin, GridPos targetMax, ArraySpec array, int copies, List<ArrayPlacement> placements,
        List<ArrayPlacement> uniquePlacements, List<OverlapDecision> overlaps,
        List<Optional<GridPos>> controllerWorlds, List<BlueprintIssue> issues, boolean valid) {
    public ArrayLayout {
        Objects.requireNonNull(transformed); Objects.requireNonNull(anchorCell); Objects.requireNonNull(array);
        placements = List.copyOf(placements); uniquePlacements = List.copyOf(uniquePlacements);
        overlaps = List.copyOf(overlaps); controllerWorlds = List.copyOf(controllerWorlds); issues = List.copyOf(issues);
        if (!valid && !uniquePlacements.isEmpty()) throw new IllegalArgumentException("invalid layout cannot expose unique placements");
    }
    public int arraySpanX() { return array.countX() - 1; }
    public int arraySpanY() { return array.countY() - 1; }
    public int arraySpanZ() { return array.countZ() - 1; }
}
