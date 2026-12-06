package com.gtnhrts.baritone.api;

/**
 * Baritone 风格的寻路目标接口。
 */
public interface Goal {
    boolean isInGoal(int x, int y, int z);

    default boolean allowsStep(int fromY, int toY) { return true; }

    double heuristic(int x, int y, int z);

    default boolean isInGoal(BlockPos3 pos) {
        return isInGoal(pos.x, pos.y, pos.z);
    }
}
