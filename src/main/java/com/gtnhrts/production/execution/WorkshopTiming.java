package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.ProductionTimeline;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.scheduling.policy.TravelAwareDispatchPolicy;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.LinkedHashMap;
import java.util.Map;

/** Client-session estimates. Never used as evidence of delivery, as a timeout, or to retry an action. */
final class WorkshopTiming {
    private WorkshopTiming() {}

    private record Machine(BlockPos3 pos, String machineId, int tier, int heat, String recipe, int controllers) {}
    private record Speed(int batches, long ticks, long nominal) {}
    private static final Map<Machine, Speed> speeds = new LinkedHashMap<>();
    private static final Map<Stop, Visit> visits = new LinkedHashMap<>();
    private static final int LIMIT = 512;

    static void clear() {
        speeds.clear();
        visits.clear();
    }

    private static <K,V> void remember(Map<K,V> samples, K key, V value) {
        samples.remove(key);
        if (samples.size() >= LIMIT) samples.remove(samples.keySet().iterator().next());
        samples.put(key, value);
    }

    private static Machine key(PlannedStage stage, WorldStation station, int parallel) {
        return new Machine(station.pos, station.machineId, station.tier, station.heatCapacity,
                stage.recipe.recipeId, Math.max(1, parallel));
    }

    static long duration(PlannedStage stage, WorldStation station, int parallel) {
        long nominal = ProductionTimeline.duration(stage, station, parallel);
        if (station == null || speeds.isEmpty() || stage.recipe.kind != RecipeStep.Kind.GT_MACHINE) return nominal;
        var sample = speeds.get(key(stage, station, parallel));
        if (sample == null) return nominal;
        if (sample.batches == stage.batches && nominal == sample.nominal) return sample.ticks;
        return Math.max(1, Math.round(nominal * ((double) sample.ticks / sample.nominal)));
    }

    /** Time one uninterrupted, fully supplied run. A stop is only a sample boundary.
     * Wait for the exact output receipt before learning from it. */
    static final class Cycle {
        private long first = -1, last = -1, stopped = -1;
        private boolean invalid;
        private int controllers;

        void invalidate() { invalid = true; }

        void observe(ActiveMachineRun run, long tick, int active) {
            if (invalid || run.assignedStation == null || run.stage.recipe.kind != RecipeStep.Kind.GT_MACHINE) return;
            if (run.boundLine != null || run.outputBlockedByInventory || run.awaitingBusSupply
                    || run.chancedShortfall || run.interruptedTransfer != null || run.waitingForCellsVisits > 0
                    || run.assignedStation.isUnderpowered()) {
                invalid = true;
                return;
            }
            // Gaps without a sampled controller cannot be charged to the machine.
            if (first >= 0 && stopped < 0 && tick - last > 1) invalid = true;
            if (active <= 0) {
                if (first >= 0 && stopped < 0) stopped = tick;
                return;
            }
            if (first < 0) {
                if (run.hasRemainingInputsToLoad()) {
                    // The signal can precede the input receipt during loading. A later
                    // partial refill or an already harvested batch is not a full sample.
                    if (run.loadedOnce || run.collectedOutput > 0) invalid = true;
                    return;
                }
                first = tick;
                controllers = run.controllerCount();
            }
            if (controllers != run.controllerCount() || stopped >= 0 && tick - stopped > 3) invalid = true;
            stopped = -1;
            last = tick;
        }

        void confirm(ActiveMachineRun run) {
            if (invalid || first < 0 || stopped < 0 || last <= first || run.hasRemainingInputsToLoad()
                    || !run.isComplete() || run.collectedOutput != run.stage.expectedOutputCount
                    || run.outputBlockedByInventory || run.stage.recipe.hasChancedInputs()
                    || run.stage.recipe.outputChance != 10000 || run.stage.recipe.isTreeFarm()
                    || (long) run.stage.batches * run.stage.recipe.primaryOutputCount != run.collectedOutput) return;
            long elapsed = stopped - first;
            long nominal = ProductionTimeline.duration(run.stage, run.assignedStation, controllers);
            if (nominal <= 0 || elapsed > nominal * 2 + 20) return;
            // Keep the latest clean run so switching an accelerator on or off takes effect immediately.
            remember(speeds, key(run.stage, run.assignedStation, controllers),
                    new Speed(run.stage.batches, elapsed, nominal));
        }

        long remaining(ActiveMachineRun run, long now) {
            var station = run.assignedStation;
            int parallel = run.controllerCount();
            long nominal = ProductionTimeline.duration(run.stage, station, parallel);
            long predicted = duration(run.stage, station, parallel);
            long activeTime = first < 0 ? 0 : Math.max(0, now - first);
            if (stopped >= 0 && !invalid) return 0;
            if (first >= 0 && !invalid && predicted < nominal
                    && activeTime > predicted + Math.max(8, predicted / 4)) {
                // A torch may have been removed. Stop waiting on the old acceleration factor.
                speeds.remove(key(run.stage, station, parallel));
                predicted = nominal;
            }
            if (invalid || first < 0) return Math.max(0L, nominal - Math.max(0L, now - run.loadedAtTick));
            return Math.max(0L, predicted - activeTime);
        }
    }

    enum Role { FETCH, LOAD, COLLECT }
    private record Stop(Role role, BlockPos3 pos) {}
    record Visit(int walking, int opening, int handling, int syncing, double distance) {
        int service() { return opening + handling + syncing; }
    }

    static final class VisitClock {
        private Role role;
        private BlockPos3 pos, origin;
        private int walking, opening, handling, syncing;

        void start(Role type, BlockPos3 target) {
            role = type;
            pos = target;
            origin = null;
            walking = opening = handling = syncing = 0;
        }

        boolean measuring() { return role != null; }

        void tick(BlockPos3 feet, boolean navigating, boolean open, boolean pending) {
            if (role == null) return;
            if (origin == null) origin = feet;
            if (pending) syncing++;
            else if (open) handling++;
            else if (navigating) walking++;
            else opening++;
        }

        Visit finish(BlockPos3 feet, boolean progressed) {
            if (role == null) return null;
            var stop = new Stop(role, pos);
            role = null;
            double distance = feet == null || origin == null ? 0 : Math.sqrt(origin.distSq(feet));
            var visit = new Visit(walking, opening, handling, syncing, distance);
            if (progressed && visit.service() > 0 && visit.service() <= 400 && walking <= 600) {
                remember(visits, stop, visit);
                // The heuristic dispatcher chooses a storage location after it has picked a stage.
                if (stop.role == Role.FETCH && stop.pos != null) remember(visits, new Stop(Role.FETCH, null), visit);
            }
            return visit;
        }
    }

    /** One comparable visit, including the observed walk. No scheduling defaults in the HUD. */
    static long measuredVisit(Role role, BlockPos3 pos) {
        var sample = visits.get(new Stop(role, pos));
        return sample == null ? 0 : sample.walking + sample.service();
    }

    static int service(Role role, BlockPos3 pos) {
        var sample = visits.get(new Stop(role, pos));
        if (sample != null) return sample.service();
        return TravelAwareDispatchPolicy.GUI_REOPEN_OVERHEAD_TICKS + (role == Role.FETCH ? 12 : 18);
    }

    static long walk(BlockPos3 from, BlockPos3 to, Role role) {
        if (from == null || to == null || WorldStation.isZeroWalkVirtualStorage(to)) return 0;
        double distance = Math.max(0, Math.sqrt(from.distSq(to)) - 2.5);
        var sample = visits.get(new Stop(role, to));
        double rate = TravelAwareDispatchPolicy.SPRINT_BLOCKS_PER_TICK;
        if (sample != null && sample.walking > 0 && sample.distance > 2.5)
            rate = Math.max(0.05, Math.min(1.5, sample.distance / sample.walking));
        return (long) Math.ceil(distance / rate);
    }
}
