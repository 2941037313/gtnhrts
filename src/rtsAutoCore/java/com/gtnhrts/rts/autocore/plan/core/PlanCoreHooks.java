package com.gtnhrts.rts.autocore.plan.core;

/**
 * Explicit seam for later planner packages. Null methods fall back to the minimal defaults;
 * a hook instance is not mutated by the solver and may be reused across solves.
 */
public interface PlanCoreHooks {

    default BatchPlanner batchPlanner() {
        return null;
    }

    default StagePass stagePass() {
        return null;
    }

    default RouteOrder routeOrder() {
        return null;
    }

    default StationSelector stationSelector() {
        return null;
    }

    default SearchGuard guard() {
        return null;
    }

    default SearchFrontier frontier() {
        return null;
    }

    static PlanCoreHooks defaults() {
        return new PlanCoreHooks() {
        };
    }
}
