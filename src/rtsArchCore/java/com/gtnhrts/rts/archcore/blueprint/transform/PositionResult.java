package com.gtnhrts.rts.archcore.blueprint.transform;

import com.gtnhrts.rts.api.blueprint.Bounds;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Single-copy anchor formula result. origin is target origin C, world is anchor cell W.
 * On overflow/blocker valid() is false and origin/targetBounds may be null; callers must check valid first.
 */
public record PositionResult(GridPos origin, GridPos world, Optional<GridPos> controllerWorld,
        Bounds targetBounds, List<BlueprintIssue> issues) {
    public PositionResult {
        Objects.requireNonNull(world, "world"); Objects.requireNonNull(controllerWorld, "controllerWorld");
        issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
    }
    public boolean valid() { return noBlockers(issues); }
    static boolean noBlockers(List<BlueprintIssue> issues) { for (BlueprintIssue i : issues) if (com.gtnhrts.rts.archcore.blueprint.model.BlueprintIssues.isBlocking(i)) return false; return true; }
    public GridPos targetMin() { return targetBounds == null ? null : targetBounds.min(); }
    public GridPos targetMax() { return targetBounds == null ? null : addSize(targetBounds.min(), targetBounds.size()); }
    private static GridPos addSize(GridPos min, GridPos size) { return new GridPos(min.x()+size.x()-1, min.y()+size.y()-1, min.z()+size.z()-1); }
}
