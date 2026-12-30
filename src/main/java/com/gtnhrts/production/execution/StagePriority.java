package com.gtnhrts.production.execution;

import com.gtnhrts.production.lines.ProductionLineRecipeBridge;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionTimeline;

/** Compared only after the upstream, station, tool, power and stock checks passed. */
record StagePriority(int bucketOrder, boolean essential, boolean canLoadNow, long branchTicks, long machineTicks,
                     int layer, double cost) {
    // Keep the existing locality optimizations for work shorter than a typical round trip.
    static final int LONG_OPERATION = 160;

    static StagePriority pending(ProductionPlan plan, ProductionPlan.PlannedStage stage, long duration,
                                 boolean canLoadNow, int bucketOrder, boolean essential, int layer, double cost) {
        // Preparing the inputs of a slow machine can be more urgent than starting a shorter machine.
        // The actual station may be faster than the one chosen at planning time.
        long own = stage.runsIndependently() ? duration : 0;
        long branch = plan.criticalPathTicks(stage.stageIndex, duration);
        if (branch < LONG_OPERATION || own == 0 && plan.downstreamMachineTicks(stage.stageIndex) == 0) branch = 0;
        return new StagePriority(bucketOrder, essential, canLoadNow, branch,
                branch > 0 ? own : 0, layer, cost);
    }

    long readyTicks() { return canLoadNow ? branchTicks : 0; }

    boolean before(StagePriority other) {
        if (other == null) return true;
        if (bucketOrder != other.bucketOrder) return bucketOrder < other.bucketOrder;
        if (essential != other.essential) return essential;
        if (readyTicks() != other.readyTicks()) return readyTicks() > other.readyTicks();
        if (branchTicks != other.branchTicks) return branchTicks > other.branchTicks;
        if (machineTicks != other.machineTicks) return machineTicks > other.machineTicks;
        if (layer != other.layer) return layer < other.layer;
        return cost < other.cost;
    }

    /** Let other machines start after a missed pickup or full tank. Restore normal priority at
     * the next periodic check, even if a long queue has kept us away from this machine. */
    static boolean retryingProbe(ActiveMachineRun run, long tick) {
        if (run.isComplete()) return false;
        boolean retry = run.emptyCollectVisits > 0 || run.waitingForFirstOutput() && !run.hasRemainingInputsToLoad()
                || run.lastFluidLoadStoppedByTankFull && run.hasRemainingInputsToLoad()
                        && run.remainingItemsToLoad.values().stream().noneMatch(amount -> amount > 0);
        return retry && tick < ActiveMachineRun.nextOutputCheck(run.lastVisitTick, -1,
                run.estimatedAssignedDurationTicks(), run.controllerCount());
    }

    /** Only rank a due, safe visit. A burning furnace can be out of inputs after its loaded wave. */
    static long refillTicks(ProductionPlan plan, ActiveMachineRun run, boolean working, long tick) {
        if (!run.hasRemainingInputsToLoad() || run.isComplete() || run.outputBlockedByInventory
                || run.safeFluidOnly || retryingProbe(run, tick) || run.waitingForCellsVisits > 0
                || working && !run.furnaceWaveDue(tick) && !run.solidRefillDue(tick) && !lastFluidRound(run)) return 0;
        long duration = ProductionTimeline.duration(run.stage, run.assignedStation, run.controllerCount());
        long left = remainingTicks(duration, run.stage.expectedOutputCount, run.collectedOutput);
        long branch = plan.criticalPathTicks(run.stage.stageIndex, left);
        return branch >= LONG_OPERATION ? branch : 0;
    }

    /** Bring the next load of water while the last fully supplied round is still being processed.
     * This is a scheduling hint only. Tank space and poured amounts are checked at the machine. */
    private static boolean lastFluidRound(ActiveMachineRun run) {
        var stage = run.stage;
        if (!run.loadedOnce || run.boundLine != null || run.lastFluidLoadStoppedByTankFull
                || stage.recipe.outputChance < 10000 || stage.recipe.hasChancedInputs()
                || run.remainingFluidsToLoad.values().stream().noneMatch(amount -> amount > 0)) return false;
        int supplied = ProductionLineRecipeBridge.LineExecutionPolicy.computeFullyFedBatches(
                stage.batches, stage.consumedInputs, run.remainingItemsToLoad, run.remainingFluidsToLoad);
        int collected = run.collectedOutput / Math.max(1, stage.recipe.primaryOutputCount);
        return supplied > collected && supplied - collected <= run.controllerCount();
    }

    static long remainingTicks(long duration, int expected, int received) {
        if (duration <= 0 || expected <= 0 || received >= expected) return 0;
        // Split the quotient before multiplying. Large batch durations can already approach Long.MAX_VALUE.
        long pending = expected - Math.max(0, received);
        return duration / expected * pending + (duration % expected * pending + expected - 1) / expected;
    }
}
