package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.autocore.recipe.direction.RouteOption;

/** P061 seam for route ordering; P057 only compares pinned/recycle/id facts by default. */
@FunctionalInterface
public interface RouteOrder {

    int compare(RouteFacts left, RouteFacts right);

    record RouteFacts(RouteOption option, int stageIndex) {
        public RouteFacts {
            if (option == null || stageIndex < 0) {
                throw new IllegalArgumentException("route option and non-negative stageIndex required");
            }
        }
    }
}
