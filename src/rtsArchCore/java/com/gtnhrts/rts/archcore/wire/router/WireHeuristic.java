package com.gtnhrts.rts.archcore.wire.router;

import com.gtnhrts.rts.api.blueprint.GridPos;

/** Admissible Manhattan heuristic using integer arithmetic only. */
public final class WireHeuristic {
    private WireHeuristic() {
    }

    public static long manhattan(GridPos a, GridPos b) {
        return Math.abs((long) a.x() - b.x()) + Math.abs((long) a.y() - b.y())
                + Math.abs((long) a.z() - b.z());
    }

    public static long estimate(GridPos pos, GridPos target, WireCostModel cost) {
        long distance = manhattan(pos, target);
        if (cost.heuristicStep() == 0) {
            return 0;
        }
        try {
            return Math.multiplyExact(distance, (long) cost.heuristicStep());
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }
}
