package com.gtnhrts.rts.archcore.build.plan;

import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.BuildSite;
import com.gtnhrts.rts.api.build.StructureSpec;
import com.gtnhrts.rts.archcore.projection.ProjectionModel;
import java.util.List;
import java.util.Objects;

/** Immutable pure input to work-order planning; no world, stock, task or ledger access. */
public record WorkOrderRequest(BuildPlan plan, BuildSite site, ProjectionModel projection, StagePolicy stagePolicy,
        List<StructureSpec> structures, long observedAtTick) {
    public WorkOrderRequest {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(site, "site");
        Objects.requireNonNull(projection, "projection");
        Objects.requireNonNull(stagePolicy, "stagePolicy");
        structures = List.copyOf(Objects.requireNonNull(structures, "structures"));
        if (observedAtTick < 0L) throw new IllegalArgumentException("observedAtTick must be >= 0");
    }
}
