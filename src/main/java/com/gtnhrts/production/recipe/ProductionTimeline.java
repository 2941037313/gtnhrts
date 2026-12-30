package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.function.IntFunction;
import java.util.function.IntToLongFunction;

/** Processing time only. The execution order and inventory reservations remain owned by the scheduler. */
public final class ProductionTimeline {
    public enum State { PENDING, ACTIVE, DONE }

    /** Null observation means pending. Only completion receipts can produce DONE. */
    public record Observation(boolean completed, long elapsed, long working, int received,
                              WorldStation assigned, int parallel) {}

    public record Step(State state, long elapsed, long duration, long remaining, int percent,
                       boolean estimated, int received) {
        private static Step pending(long duration) {
            return new Step(State.PENDING, 0, duration, duration, 0, false, 0);
        }
    }

    private static final Object PLAYER = new Object();
    private final Step[] steps;
    private final long remaining;
    private final long[] starts;
    private final int[] previous;
    private final int workPercent;
    private final int activeCount;
    private final int doneCount;
    private final int bottleneck;
    private final boolean overdue;

    public Step step(int index) { return steps[index]; }
    public long remainingTicks() { return remaining; }
    public int bottleneck() { return bottleneck; }
    public boolean overdue() { return overdue; }
    /** Time until dispatch, measured from this snapshot. */
    public long startInTicks(int index) { return starts[index]; }
    /** Last prerequisite, machine occupant or tool holder on the estimated path. */
    public int waitsFor(int index) { return previous[index]; }
    /** Progress is weighted by processing work, so completing a tiny step cannot hide a long bottleneck. */
    public int workPercent() { return workPercent; }
    public int activeCount() { return activeCount; }
    public int doneCount() { return doneCount; }
    public int pendingCount() { return steps.length - activeCount - doneCount; }

    private static final class ToolFamily {
        boolean hasVariants;
        final LinkedHashSet<Resource> held = new LinkedHashSet<>();
    }

    /** If several machines could take the same step, only the first one to become idle
     * needs to wake it. Other queues skip that ticket even if the step has since requeued. */
    private static final class Ticket {
        final int step;
        boolean notified;

        Ticket(int step) { this.step = step; }
    }

    /** An unavailable step holds nothing until it can take all of its resources together. */
    private static final class Resource {
        final ItemKey tool;
        final ToolFamily family;
        PriorityQueue<Ticket> waiting;
        int last = -1;
        boolean busy;

        Resource() { tool = null; family = null; }

        Resource(ItemKey tool, HashMap<String, ToolFamily> families) {
            this.tool = tool;
            int signature = tool.registryId.indexOf("#tic=");
            String type = signature < 0 ? tool.registryId : tool.registryId.substring(0, signature);
            family = families.computeIfAbsent(type, key -> new ToolFamily());
            family.hasVariants |= signature >= 0 || tool.meta == ItemKey.WILDCARD_META;
        }

        Resource blocker() {
            if (busy) return this;
            // As in ActiveMachineRun.locksTool, a wildcard can match two different molds.
            // Those molds do not conflict with each other while the wildcard is idle.
            if (family != null && family.hasVariants) {
                for (var other : family.held)
                    if (tool.matches(other.tool) || other.tool.matches(tool)) return other;
            }
            return null;
        }

        void enqueue(Ticket ticket, Comparator<Ticket> priority) {
            if (waiting == null) waiting = new PriorityQueue<>(priority);
            waiting.add(ticket);
        }

        void wakeNext(PriorityQueue<Integer> ready, Resource[] source, int[] previous) {
            if (busy || waiting == null) return;
            while (!waiting.isEmpty()) {
                Ticket ticket = waiting.remove();
                if (ticket.notified) continue;
                ticket.notified = true;
                source[ticket.step] = this;
                previous[ticket.step] = last;
                ready.add(ticket.step);
                break;
            }
        }
    }

    public ProductionTimeline(ProductionPlan plan, IntFunction<Observation> observations) {
        this(plan, observations, null);
    }

    /** Optional display-only forecast. Preserve the dependency, tool and physical station constraints. */
    public ProductionTimeline(ProductionPlan plan, IntFunction<Observation> observations, IntToLongFunction forecast) {
        int n = plan.stages.size();
        steps = new Step[n];
        var stations = new WorldStation[n];
        boolean late = false;
        int active = 0, done = 0;
        double totalWork = 0, completeWork = 0;
        for (int i = 0; i < n; i++) {
            var stage = plan.stages.get(i);
            var observation = observations == null ? null : observations.apply(i);
            var station = observation != null && observation.assigned != null ? observation.assigned : stage.station;
            int parallel = observation == null ? 1 : Math.max(1, observation.parallel);
            long duration = duration(stage, station, parallel);
            stations[i] = station;
            if (observation == null) {
                steps[i] = Step.pending(duration);
            } else if (observation.completed) {
                done++;
                steps[i] = new Step(State.DONE, observation.elapsed, duration, 0, 100, false, stage.expectedOutputCount);
            } else {
                active++;
                int target = Math.max(1, stage.expectedOutputCount);
                int received = Math.min(target, Math.max(0, observation.received));
                double actual = received / (double) target;
                double work = Math.min(1.0, Math.max(0, observation.working) / (double) duration);
                int percent = Math.min(99, (int) Math.floor(100 * Math.max(actual, work)));
                long left = Math.max(1, duration - Math.max(observation.working, (long) (duration * actual)));
                steps[i] = new Step(State.ACTIVE, observation.elapsed, duration, left, percent, work > actual, received);
                late |= observation.working >= duration || received == target;
            }
            if (forecast != null && steps[i].state != State.DONE) {
                var step = steps[i];
                long left = Math.max(1, forecast.applyAsLong(i));
                duration = Math.max(duration, left);
                steps[i] = new Step(step.state, step.elapsed, duration, left, step.percent, true, step.received);
            }
            totalWork += duration;
            completeWork += duration - steps[i].remaining;
        }
        overdue = late;
        activeCount = active;
        doneCount = done;

        // Actual assignments can differ from the preview. Rebuild machine identities from observations.
        var schedule = schedule(plan.stages, steps, stations, new ParallelScheduler.PhysicalMachines(Arrays.asList(stations)),
                Map.of(), i -> plan.criticalPathTicks(i, steps[i].remaining));
        starts = schedule.starts;
        previous = schedule.previous;
        remaining = schedule.remaining;
        workPercent = n == 0 ? 0 : schedule.tail < 0 ? 100 : Math.min(99, (int) (completeWork * 100 / totalWork));
        int longest = -1;
        for (int i = schedule.tail; i >= 0; i = previous[i]) {
            if (longest < 0 || steps[i].remaining >= steps[longest].remaining) longest = i;
        }
        bottleneck = longest;
    }

    /** Pick an equivalent machine only at the instant when work and tools are ready. Otherwise
     * a short, queued step can reserve a machine ahead of a newly unlocked critical branch. */
    static void assignIdlePeers(List<PlannedStage> stages, Map<Integer, List<WorldStation>> peers,
                                ParallelScheduler.PhysicalMachines machines) {
        int n = stages.size();
        var stations = new WorldStation[n];
        var steps = new Step[n];
        var path = new long[n];
        for (int i = n - 1; i >= 0; i--) {
            var stage = stages.get(i);
            stations[i] = stage.station;
            steps[i] = Step.pending(duration(stage, stage.station, 1));
            path[i] = add(steps[i].duration, path[i]);
            for (int dep : stage.dependsOn) path[dep] = Math.max(path[dep], path[i]);
        }
        schedule(stages, steps, stations, machines, peers, i -> path[i]);
        for (int i : peers.keySet()) {
            var step = stages.get(i);
            if (stations[i] != step.station) stages.set(i, new PlannedStage(i, step.recipe, stations[i], step.batches,
                    step.expectedOutputCount, step.consumedInputs, step.requiredTools, step.dependsOn));
        }
    }

    private record Schedule(long[] starts, int[] previous, int tail, long remaining) {}

    private static Schedule schedule(List<PlannedStage> stages, Step[] steps, WorldStation[] stations,
                                     ParallelScheduler.PhysicalMachines machines,
                                     Map<Integer, List<WorldStation>> peers, IntToLongFunction path) {
        int n = steps.length;
        var starts = new long[n];
        var previous = new int[n];
        Arrays.fill(previous, -1);
        var end = new long[n];
        var waiting = new int[n];
        var dependents = new ArrayList<List<Integer>>(n);
        var byStation = new HashMap<Object, Resource>();
        var byTool = new HashMap<ItemKey, Resource>();
        var families = new HashMap<String, ToolFamily>();
        var needs = new Resource[n][];
        var source = new Resource[n];
        var finishing = new PriorityQueue<Integer>(Comparator.<Integer>comparingLong(i -> end[i])
                .thenComparingInt(i -> i));
        var priority = Comparator.<Integer>comparingInt(i -> steps[i].state == State.ACTIVE ? 0 : 1)
                .thenComparingLong(i -> -path.applyAsLong(i))
                .thenComparingLong(i -> stages.get(i).runsIndependently() ? -steps[i].remaining : 0)
                .thenComparingInt(i -> i);
        var ready = new PriorityQueue<>(priority);
        Comparator<Ticket> ticketOrder = (a, b) -> priority.compare(a.step, b.step);
        for (int i = 0; i < n; i++) {
            var step = steps[i];
            dependents.add(new ArrayList<>());
            if (step.state == State.DONE) continue;
            var stage = stages.get(i);
            Object lane = lane(stage, stations[i], machines);
            var required = needs[i] = new Resource[1 + stage.requiredTools.size()];
            required[0] = byStation.computeIfAbsent(lane, key -> new Resource());
            for (int t = 0; t < stage.requiredTools.size(); t++) {
                var key = stage.requiredTools.get(t);
                required[t + 1] = byTool.computeIfAbsent(key, tool -> new Resource(tool, families));
            }
            for (int dependency : stage.dependsOn) {
                if (dependency < 0 || dependency >= i || steps[dependency].state == State.DONE) continue;
                dependents.get(dependency).add(i);
                waiting[i]++;
            }
            if (waiting[i] == 0) ready.add(i);
        }

        long now = 0;
        int tail = -1;
        while (!ready.isEmpty() || !finishing.isEmpty()) {
            while (!ready.isEmpty()) {
                int i = ready.remove();
                Resource blocker = null;
                for (int t = 1; t < needs[i].length; t++) {
                    blocker = needs[i][t].blocker();
                    if (blocker != null) break;
                }
                if (blocker == null && needs[i][0].busy) {
                    // Select the first idle peer, keeping the original station if possible.
                    blocker = needs[i][0];
                    for (var peer : peers.getOrDefault(i, List.of())) {
                        var resource = byStation.computeIfAbsent(lane(stages.get(i), peer, machines), key -> new Resource());
                        if (!resource.busy) {
                            needs[i][0] = resource;
                            stations[i] = peer;
                            blocker = null;
                            break;
                        }
                    }
                }
                if (blocker != null) {
                    var ticket = new Ticket(i);
                    blocker.enqueue(ticket, ticketOrder);
                    if (blocker == needs[i][0]) {
                        for (var peer : peers.getOrDefault(i, List.of()))
                            byStation.get(lane(stages.get(i), peer, machines)).enqueue(ticket, ticketOrder);
                    }
                } else {
                    for (var resource : needs[i]) {
                        resource.busy = true;
                        resource.last = i;
                        if (resource.family != null && resource.family.hasVariants) resource.family.held.add(resource);
                    }
                    starts[i] = now;
                    end[i] = add(now, steps[i].remaining);
                    finishing.add(i);
                    if (tail < 0 || end[i] > end[tail]) tail = i;
                }
                // A released machine's first candidate might still lack a mold. Let its next
                // candidate compete now, without polling all blocked steps at every completion.
                if (source[i] != null) source[i].wakeNext(ready, source, previous);
            }
            if (finishing.isEmpty()) break;
            now = end[finishing.peek()];
            // Finish all simultaneous operations before selecting any new work.
            while (!finishing.isEmpty() && end[finishing.peek()] == now) {
                int i = finishing.remove();
                for (var resource : needs[i]) {
                    if (!resource.busy) continue;
                    resource.busy = false;
                    if (resource.family != null && resource.family.hasVariants) resource.family.held.remove(resource);
                    resource.wakeNext(ready, source, previous);
                }
                for (int child : dependents.get(i)) {
                    if (--waiting[child] == 0) {
                        previous[child] = i;
                        ready.add(child);
                    }
                }
            }
        }
        return new Schedule(starts, previous, tail, tail < 0 ? 0 : end[tail]);
    }

    public static long duration(ProductionPlan.PlannedStage stage, WorldStation station, int parallel) {
        return duration(stage.recipe, station, stage.batches, parallel);
    }

    public static long duration(RecipeStep recipe, WorldStation station, int batches, int parallel) {
        // Live crafting recipes use a one-tick placeholder. Search and merge already cap plain
        // workbench stages at one grid fill. The 64-furnace order in
        // ae2_workbench_e2e took 29–32 ticks for a single fill and Shift pickup.
        if (recipe.kind == RecipeStep.Kind.CRAFTING_3X3 && recipe.durationTicks == 1
                && !recipe.craftingGrid.isEmpty() && recipe.extraOutputs.isEmpty()
                && recipe.inputs.stream().noneMatch(input -> input.nonConsumed || input.isProgrammedCircuit)) {
            return 30;
        }
        long rounds = 1 + (Math.max(1, batches) - 1L) / Math.max(1, parallel);
        return rounds * WorldStation.estimateDurationTicksOn(station, recipe, 1);
    }

    private static Object lane(ProductionPlan.PlannedStage stage, WorldStation station,
                               ParallelScheduler.PhysicalMachines machines) {
        var recipe = stage.recipe;
        if (station == null || recipe.isCraftingRecipe() || recipe.isTinkersRecipe()
                || recipe.kind == RecipeStep.Kind.CAULDRON_WASH || recipe.kind == RecipeStep.Kind.WATER_FILL) return PLAYER;
        // A smeltery can melt multiple materials in separate slots at the same time.
        if (recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT) return stage;
        return machines.id(station.getTelemetryPos());
    }

    public static long add(long ticks, long more) {
        return more > Long.MAX_VALUE - ticks ? Long.MAX_VALUE : ticks + more;
    }
}
