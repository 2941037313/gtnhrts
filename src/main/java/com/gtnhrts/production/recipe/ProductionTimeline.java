package com.gtnhrts.production.recipe;

import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.PriorityQueue;
import java.util.function.IntFunction;

/** Processing time only. The execution order and inventory reservations remain owned by the scheduler. */
public final class ProductionTimeline {
    public enum State { PENDING, ACTIVE, DONE }

    /** Null observation means pending. Only completion receipts can produce DONE. */
    public record Observation(boolean completed, long elapsed, long working, int received,
                              WorldStation assigned, int parallel) {}

    public record Step(State state, long elapsed, long duration, long remaining, int percent,
                       boolean estimated, int received) {}

    private static final Object PLAYER = new Object();
    private final Step[] steps;
    private final long remaining;
    private final int bottleneck;
    private final boolean overdue;

    public Step step(int index) { return steps[index]; }
    public long remainingTicks() { return remaining; }
    public int bottleneck() { return bottleneck; }
    public boolean overdue() { return overdue; }

    public ProductionTimeline(ProductionPlan plan, IntFunction<Observation> observations) {
        int n = plan.stages.size();
        steps = new Step[n];
        var lanes = new Object[n];
        boolean late = false;
        for (int i = 0; i < n; i++) {
            var stage = plan.stages.get(i);
            var observation = observations == null ? null : observations.apply(i);
            var station = observation != null && observation.assigned != null ? observation.assigned : stage.station;
            int parallel = observation == null ? 1 : Math.max(1, observation.parallel);
            long duration = duration(stage, station, parallel);
            lanes[i] = lane(stage, station);
            if (observation == null) {
                steps[i] = new Step(State.PENDING, 0, duration, duration, 0, false, 0);
            } else if (observation.completed) {
                steps[i] = new Step(State.DONE, observation.elapsed, duration, 0, 100, false, stage.expectedOutputCount);
            } else {
                int target = Math.max(1, stage.expectedOutputCount);
                int received = Math.min(target, Math.max(0, observation.received));
                double actual = received / (double) target;
                double work = Math.min(1.0, Math.max(0, observation.working) / (double) duration);
                int percent = Math.min(99, (int) Math.floor(100 * Math.max(actual, work)));
                long left = Math.max(1, duration - Math.max(observation.working, (long) (duration * actual)));
                steps[i] = new Step(State.ACTIVE, observation.elapsed, duration, left, percent, work > actual, received);
                late |= observation.working >= duration || received == target;
            }
        }
        overdue = late;

        // Release work in order of material availability. Thus a later, already-ready job
        // can use an idle processor before a job still waiting for a different machine.
        var dependents = new ArrayList<List<Integer>>(n);
        var waiting = new int[n];
        var end = new long[n];
        var previous = new int[n];
        Arrays.fill(previous, -1);
        for (int i = 0; i < n; i++) dependents.add(new ArrayList<>());
        var ready = new PriorityQueue<Integer>(Comparator.<Integer>comparingLong(i -> end[i])
                .thenComparingInt(i -> steps[i].state == State.ACTIVE ? 0 : 1)
                .thenComparingLong(i -> plan.stages.get(i).runsIndependently() ? -steps[i].remaining : 0)
                .thenComparingInt(i -> -plan.downstreamMachineTicks(i))
                .thenComparingInt(i -> i));
        for (int i = 0; i < n; i++) {
            if (steps[i].state == State.DONE) continue;
            for (int dependency : plan.stages.get(i).dependsOn) {
                if (dependency < 0 || dependency >= i || steps[dependency].state == State.DONE) continue;
                dependents.get(dependency).add(i);
                waiting[i]++;
            }
            if (waiting[i] == 0) ready.add(i);
        }

        var last = new HashMap<Object, Integer>();
        int tail = -1;
        while (!ready.isEmpty()) {
            int i = ready.remove();
            Integer occupant = last.put(lanes[i], i);
            if (occupant != null && end[occupant] > end[i]) {
                previous[i] = occupant;
                end[i] = end[occupant];
            }
            end[i] = add(end[i], steps[i].remaining);
            if (tail < 0 || end[i] > end[tail]) tail = i;
            for (int child : dependents.get(i)) {
                if (end[i] > end[child]) {
                    previous[child] = i;
                    end[child] = end[i];
                }
                if (--waiting[child] == 0) ready.add(child);
            }
        }
        remaining = tail < 0 ? 0 : end[tail];
        int longest = -1;
        for (int i = tail; i >= 0; i = previous[i]) {
            if (longest < 0 || steps[i].remaining >= steps[longest].remaining) longest = i;
        }
        bottleneck = longest;
    }

    private static long duration(ProductionPlan.PlannedStage stage, WorldStation station, int parallel) {
        var recipe = stage.recipe;
        // Live crafting recipes use a one-tick placeholder. Search and merge already cap plain
        // workbench stages at one grid fill. The 64-furnace order in
        // ae2_workbench_e2e took 29–32 ticks for a single fill and Shift pickup.
        if (recipe.kind == RecipeStep.Kind.CRAFTING_3X3 && recipe.durationTicks == 1
                && !recipe.craftingGrid.isEmpty() && recipe.extraOutputs.isEmpty()
                && recipe.inputs.stream().noneMatch(input -> input.nonConsumed || input.isProgrammedCircuit)) {
            return 30;
        }
        long rounds = 1 + (Math.max(1, stage.batches) - 1L) / parallel;
        return rounds * WorldStation.estimateDurationTicksOn(station, recipe, 1);
    }

    private static Object lane(ProductionPlan.PlannedStage stage, WorldStation station) {
        var recipe = stage.recipe;
        if (station == null || recipe.isCraftingRecipe() || recipe.isTinkersRecipe()
                || recipe.kind == RecipeStep.Kind.CAULDRON_WASH || recipe.kind == RecipeStep.Kind.WATER_FILL) return PLAYER;
        // A smeltery can melt multiple materials in separate slots at the same time.
        if (recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT) return stage;
        return station.getTelemetryPos();
    }

    public static long add(long ticks, long more) {
        return more > Long.MAX_VALUE - ticks ? Long.MAX_VALUE : ticks + more;
    }
}
