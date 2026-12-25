package com.gtnhrts.rts.archcore.blueprint.diff;

import com.gtnhrts.rts.api.blueprint.ArraySpec;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.archcore.blueprint.transform.ArrayLayout;
import java.util.List;
import java.util.Objects;

/** Ordered executable actions; invalid/incomplete plans expose no steps and cannot be executed. */
public record PlacementPlan(List<PlanStep> steps, GridPos anchorCell, ArraySpec array, ArrayLayout layout,
        boolean valid, boolean complete, List<BlueprintIssue> issues) {
    public PlacementPlan {
        Objects.requireNonNull(anchorCell); Objects.requireNonNull(array); Objects.requireNonNull(layout);
        steps=List.copyOf(steps); issues=List.copyOf(issues);
        if(!valid && !steps.isEmpty()) throw new IllegalArgumentException("invalid plan cannot expose executable steps");
    }
    public static PlacementPlan invalid(GridPos anchor, ArraySpec array, ArrayLayout layout, List<BlueprintIssue> issues) {
        return new PlacementPlan(List.of(),anchor,array,layout,false,false,issues);
    }
}
