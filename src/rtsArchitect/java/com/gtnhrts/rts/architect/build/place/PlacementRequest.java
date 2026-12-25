package com.gtnhrts.rts.architect.build.place;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.BuildStep;
import com.gtnhrts.rts.api.build.PlacementCell;
import java.util.Objects;

/** Immutable cell intent sent to an injected bridge; expectedBefore is supplied by the plan host snapshot. */
public record PlacementRequest(BuildPlan plan, BuildStep step, PlacementCell cell, BlockIdentity expectedBefore) {
    public PlacementRequest {
        Objects.requireNonNull(plan); Objects.requireNonNull(step); Objects.requireNonNull(cell);
    }
    public GridPos target() { return cell.target(); }
    public int stepIndex() { return step.index(); }
    public String idempotencyKey() { return plan.planId() + ":" + step.index() + ":" + cell.target().x() + "," + cell.target().y() + "," + cell.target().z() + ":" + cell.copyIndex(); }
}
