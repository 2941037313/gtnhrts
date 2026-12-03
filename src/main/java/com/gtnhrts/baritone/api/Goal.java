package com.gtnhrts.baritone.api;

/**
 * Baritone-style pathfinding goal interface.
 */
public interface Goal {
    boolean isInGoal(int x, int y, int z);

    double heuristic(int x, int y, int z);

    default boolean isInGoal(BlockPos3 pos) {
        return isInGoal(pos.x, pos.y, pos.z);
    }
}
