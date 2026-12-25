package com.gtnhrts.rts.autocore.nav;

import com.gtnhrts.rts.api.world.WorldPos;

/** Admissible 3D Manhattan heuristic in the frozen P039 cost scale. */
public final class NavHeuristic {
    private NavHeuristic() { }

    public static double estimate(WorldPos from, WorldPos goal) {
        if (from == null || goal == null || from.dimension() != goal.dimension()) return Double.POSITIVE_INFINITY;
        long dx = Math.abs((long) from.pos().x() - goal.pos().x());
        long dy = Math.abs((long) from.pos().y() - goal.pos().y());
        long dz = Math.abs((long) from.pos().z() - goal.pos().z());
        return (dx + dy + dz) * 0.5d;
    }
}
