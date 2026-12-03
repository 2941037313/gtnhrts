package com.gtnhrts.baritone.pathing;

/**
 * Tick-calibrated movement costs matching cabaletta/baritone physics constants.
 */
public final class ActionCosts {
    public static final double WALK_ONE_BLOCK_COST = 20.0 / 4.317;          // ~4.633 ticks
    public static final double WALK_ONE_IN_WATER_COST = 20.0 / 2.2;         // ~9.091 ticks
    public static final double WALK_OFF_BLOCK_COST = WALK_ONE_BLOCK_COST * 0.8;
    public static final double CENTER_AFTER_FALL_COST = WALK_ONE_BLOCK_COST - WALK_OFF_BLOCK_COST;
    public static final double SPRINT_MULTIPLIER = 0.7692444761225944;
    public static final double SPRINT_ONE_BLOCK_COST = WALK_ONE_BLOCK_COST * SPRINT_MULTIPLIER; // ~3.564 ticks
    public static final double LADDER_UP_ONE_COST = 20.0 / 2.35;
    public static final double LADDER_DOWN_ONE_COST = 20.0 / 3.0;
    public static final double SNEAK_ONE_BLOCK_COST = 20.0 / 1.3;
    public static final double JUMP_ONE_BLOCK_COST = 1.1;
    public static final double FALL_ONE_BLOCK_COST = 2.0;
    public static final double SQRT_2 = Math.sqrt(2.0);
    public static final double COST_INF = 1_000_000.0;

    public static final double[] FALL_N_BLOCKS_COST = generateFallCosts();

    private ActionCosts() {}

    private static double[] generateFallCosts() {
        double[] costs = new double[256];
        for (int i = 0; i < 256; i++) {
            costs[i] = distanceToTicks(i);
        }
        return costs;
    }

    private static double distanceToTicks(double distance) {
        if (distance <= 0) return 0;
        double tmp = distance;
        int tickCount = 0;
        while (tmp > 0) {
            double fallDist = (Math.pow(0.98, tickCount) - 1.0) * -3.92;
            if (tmp <= fallDist) {
                return tickCount + tmp / fallDist;
            }
            tmp -= fallDist;
            tickCount++;
        }
        return tickCount;
    }
}
