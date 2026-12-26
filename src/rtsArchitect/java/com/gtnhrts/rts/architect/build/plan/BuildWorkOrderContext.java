package com.gtnhrts.rts.architect.build.plan;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.build.BuildSite;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.archcore.build.plan.StagePolicy;
import java.util.Objects;

/** Inputs for one build work-order create request; parentTaskId may be null for a top-level task. */
public record BuildWorkOrderContext(String orderId, Blueprint blueprint, BuildSite site, StagePolicy stagePolicy,
        TaskId parentTaskId, CancelToken cancel) {
    public BuildWorkOrderContext {
        if (orderId == null || orderId.isBlank()) throw new IllegalArgumentException("orderId must not be blank");
        Objects.requireNonNull(blueprint, "blueprint");
        Objects.requireNonNull(site, "site");
        Objects.requireNonNull(stagePolicy, "stagePolicy");
        Objects.requireNonNull(cancel, "cancel");
    }
}
