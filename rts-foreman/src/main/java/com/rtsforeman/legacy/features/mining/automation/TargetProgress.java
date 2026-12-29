package com.rtsforeman.legacy.features.mining.automation;

import com.rtsforeman.legacy.world.BlockPos3;

/** 一个实际目的地共用一次进度记录，分段寻路或重算不会重新开始计时。 */
final class TargetProgress {
    private int ticksWithoutApproach;
    private int ticksWithoutProgress;
    private double bestDistance = Double.POSITIVE_INFINITY;
    private float lastDamage;

    void reset() {
        bestDistance = Double.POSITIVE_INFINITY;
        ticksWithoutApproach = ticksWithoutProgress = 0;
        lastDamage = 0;
    }

    boolean stalled(BlockPos3 feet, BlockPos3 target, float damage) {
        double distance = feet.dist(target);
        if (distance + 0.5 < bestDistance) {
            bestDistance = distance;
            ticksWithoutApproach = 0;
            ticksWithoutProgress = 0;
        }
        // 给弯路和岩石掘进留出时间，同时限制短路径来回重算的总时长。
        if (damage > lastDamage) ticksWithoutProgress = 0;
        lastDamage = damage;
        ticksWithoutProgress++;
        ticksWithoutApproach++;
        return ticksWithoutProgress > 300 || ticksWithoutApproach > 1200;
    }
}
