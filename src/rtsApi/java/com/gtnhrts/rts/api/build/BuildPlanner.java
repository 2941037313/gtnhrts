package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.core.CancelToken;

/**
 * Pure planning boundary: produces an immutable deterministic {@link BuildPlan} for a blueprint and
 * observed site without touching the world. Long planning operations poll {@code cancel}.
 */
public interface BuildPlanner {

    BuildPlan plan(Blueprint blueprint, BuildSite site, CancelToken cancel);
}
