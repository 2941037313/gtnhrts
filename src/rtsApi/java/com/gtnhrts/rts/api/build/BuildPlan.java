package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.ArraySpec;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Pivot;
import com.gtnhrts.rts.api.blueprint.Transform;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable, deterministic build plan and single authority for build intent. The API value object
 * guarantees non-null components and defensive immutable copies only. Content rules - non-empty
 * {@code planId}/{@code sourceHash}/{@code planHash}, contiguous step indices in topological order,
 * non-negative material totals and revision - are the planner's responsibility (P089); keeping the
 * carrier permissive lets projection and recovery validators (P087/P090) report malformed or stale
 * plans as structured {@code RTS-BLD-035} issues instead of exceptions. Progress, receipts and
 * failures are never stored here: partial completion creates a new plan against a new revision
 * and marks the old plan stale.
 */
public record BuildPlan(
        String planId,
        String sourceHash,
        int dimension,
        GridPos anchorCell,
        Pivot pivot,
        Transform transform,
        ArraySpec array,
        List<BuildStep> steps,
        Map<ItemKey, Integer> materialCost,
        List<BlueprintIssue> issues,
        String planHash,
        long worldRevision) {

    public BuildPlan {
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(sourceHash, "sourceHash");
        Objects.requireNonNull(planHash, "planHash");
        Objects.requireNonNull(anchorCell, "anchorCell");
        Objects.requireNonNull(pivot, "pivot");
        Objects.requireNonNull(transform, "transform");
        Objects.requireNonNull(array, "array");
        steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
        materialCost = Map.copyOf(Objects.requireNonNull(materialCost, "materialCost"));
        issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
    }
}
