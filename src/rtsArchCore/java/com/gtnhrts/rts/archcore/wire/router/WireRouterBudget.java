package com.gtnhrts.rts.archcore.wire.router;

import com.gtnhrts.rts.api.wire.WireConstraints;

/** Effective hard budgets; API constants are ceilings and are never silently relaxed. */
public record WireRouterBudget(int maxNodes, int maxLength, int maxBends) {
    public WireRouterBudget {
        if (maxNodes <= 0 || maxLength <= 0 || maxBends < 0) {
            throw new IllegalArgumentException("invalid router budget");
        }
    }

    public static WireRouterBudget standard() {
        return new WireRouterBudget(WireConstraints.WIRE_MAX_NODES, WireConstraints.WIRE_MAX_LENGTH,
                WireConstraints.WIRE_MAX_BENDS);
    }

    /** Constraint limits are validated by WireConstraintGuard before this call. */
    public static WireRouterBudget effective(WireConstraints constraints) {
        if (constraints == null || constraints.maxLength() < 1 || constraints.maxLength() > WireConstraints.WIRE_MAX_LENGTH
                || constraints.maxBends() < 0 || constraints.maxBends() > WireConstraints.WIRE_MAX_BENDS) {
            throw new IllegalArgumentException("constraints exceed frozen limits");
        }
        return new WireRouterBudget(WireConstraints.WIRE_MAX_NODES, constraints.maxLength(), constraints.maxBends());
    }
}
