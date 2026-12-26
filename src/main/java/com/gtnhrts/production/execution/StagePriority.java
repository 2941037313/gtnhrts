package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ProductionPlan;

/** Compared only after the upstream, station, tool, power and stock checks passed. */
record StagePriority(int bucketOrder, boolean essential, int readyTicks, int branchTicks, int layer, double cost) {
    // Keep the existing locality optimizations for work shorter than a typical round trip.
    static final int LONG_OPERATION = 160;

    static StagePriority pending(ProductionPlan plan, ProductionPlan.PlannedStage stage, int duration,
                                 boolean canLoadNow, int bucketOrder, boolean essential, int layer, double cost) {
        int own = stage.runsIndependently() ? duration : 0;
        int branch = Math.max(own, plan.downstreamMachineTicks(stage.stageIndex));
        return new StagePriority(bucketOrder, essential, canLoadNow && own >= LONG_OPERATION ? own : 0,
                branch >= LONG_OPERATION ? branch : 0, layer, cost);
    }

    boolean before(StagePriority other) {
        if (other == null) return true;
        if (bucketOrder != other.bucketOrder) return bucketOrder < other.bucketOrder;
        if (essential != other.essential) return essential;
        if (readyTicks != other.readyTicks) return readyTicks > other.readyTicks;
        if (branchTicks != other.branchTicks) return branchTicks > other.branchTicks;
        if (layer != other.layer) return layer < other.layer;
        return cost < other.cost;
    }

    static int remainingTicks(int duration, int parallel, int expected, int received) {
        if (duration <= 0 || expected <= 0 || received >= expected) return 0;
        long left = (long) duration * (expected - Math.max(0, received));
        long divisor = (long) expected * Math.max(1, parallel);
        return (int) (1 + (left - 1) / divisor);
    }
}
