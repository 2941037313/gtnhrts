package com.gtnhrts.rts.architect.build.plan;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.BuildSite;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.archcore.build.plan.WorkOrder;
import com.gtnhrts.rts.archcore.projection.ProjectionRequest;
import java.util.Map;

/**
 * Read-only runtime seam supplied by P081/P086/P087/P029 and P147 host wiring. P089 never calls
 * P064 PlanService or re-plans a build; plan/replan/planForRecovery and projection are pure
 * snapshots supplied to this service. planForRecovery must not reuse an old plan id/hash.
 */
public interface WorkOrderRuntime {
    BuildPlan plan(Blueprint blueprint, BuildSite site, CancelToken cancel);

    ProjectionRequest projection(String orderId, BuildPlan plan, BuildSite site, long tick);

    BuildPlan replan(WorkOrder order, long tick);

    BuildPlan planForRecovery(String orderId, Map<String, String> taskParams, long tick);

    long tick();
}
