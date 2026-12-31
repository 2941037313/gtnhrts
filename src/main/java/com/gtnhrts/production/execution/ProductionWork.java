package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.MachineReading;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.world.WorkshopObservations;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Presentation only. Machine slots, a recipe yield, and a confirmed pickup are different facts. */
public record ProductionWork(int runId, int stageIndex, int lights, int received, int goal, int batches,
                             Contents inputs, Contents outputs,
                             double cycleMs, double totalMs, double elapsedMs, long observedMs,
                             boolean advancing, double stageFraction, long stageTicks,
                             Contents recipeInputs, Contents recipeOutputs, Contents stock, boolean estimated) {
    public ProductionWork(int runId, int stageIndex, int lights, int received, int goal, int batches,
                          Contents inputs, Contents outputs, double cycleMs, double totalMs, double elapsedMs,
                          long observedMs, boolean advancing, double stageFraction, long stageTicks) {
        this(runId, stageIndex, lights, received, goal, batches, inputs, outputs, cycleMs, totalMs, elapsedMs,
                observedMs, advancing, stageFraction, stageTicks, inputs, outputs, null, false);
    }

    static long rounds(ActiveMachineRun run, int amount) {
        int per = run.primaryPerBatch();
        var recipe = run.stage.recipe;
        boolean certain = recipe.outputChance == 10000 && !recipe.hasChancedInputs()
                && !recipe.isTreeFarm() && !run.chancedShortfall;
        int simultaneous = certain && per > 0 && amount > 0 && amount % per == 0 ? amount / per : 1;
        return 1 + (run.stage.batches - 1L) / ((long) run.controllerCount() * simultaneous);
    }

    ProductionWork project(ActiveMachineRun run, HudCycles.Estimate estimate, long now) {
        return new ProductionWork(runId, stageIndex, lights, received, goal, batches, recipeInputs, recipeOutputs,
                estimate.period(), rounds(run, estimate.amount()) * (double) estimate.period(), estimate.progress(), now, true,
                stageFraction, stageTicks, recipeInputs, recipeOutputs, null, true);
    }

    public record Material(ItemKey key, int amount, boolean chance) {
        public String name() {
            return circuit(key) ? zhEn("编程电路 ", "Circuit ") + key.meta : key.displayName;
        }
        public boolean fluid() { return ProductionHud.liquid(key); }
    }
    public record Contents(boolean live, List<Material> items, Material recipeCircuit) {
        public Contents(boolean live, List<Material> items) { this(live, items, null); }
        public Contents { items = List.copyOf(items); }
        public int displaySize() { return items.size() + (recipeCircuit == null ? 0 : 1); }
    }

    private static boolean circuit(ItemKey key) {
        return key.registryId.endsWith("integrated_circuit") || key.registryId.endsWith("programmed_circuit");
    }

    private static Contents inputs(ActiveMachineRun run, MachineReading reading) {
        var stage = run.stage;
        var recipe = stage.recipe;
        boolean live = reading != null && !reading.inputs().isEmpty();
        var result = live ? observed(reading.inputs(), null) : new ArrayList<Material>();
        int number = recipe.requiredCircuit;
        for (var spec : recipe.inputs) {
            if (spec.isProgrammedCircuit) {
                number = spec.circuitNumber;
                continue;
            }
            if (live) continue;
            ItemKey chosen = null;
            for (var key : spec.nonConsumed ? stage.requiredTools : stage.consumedInputs.keySet()) {
                if (spec.accepts(key)) {
                    chosen = key;
                    break;
                }
            }
            if (chosen == null) chosen = spec.displayAlternative();
            if (chosen != null) result.add(new Material(chosen, Math.max(1, spec.count),
                    !spec.nonConsumed && spec.consumptionChance < 10000));
        }
        if (number >= 0 && result.stream().noneMatch(m -> circuit(m.key))) {
            var setting = new Material(ItemKey.of("gregtech:gt.integrated_circuit", number, "Circuit"), 1, false);
            if (live) return new Contents(true, result, setting);
            result.add(0, setting);
        }
        return new Contents(live, result);
    }

    private static Contents outputs(ActiveMachineRun run, MachineReading reading) {
        var recipe = run.stage.recipe;
        if (reading != null && !reading.expected().isEmpty())
            return new Contents(true, observed(reading.expected(), recipe.primaryOutput));
        var result = new ArrayList<Material>();
        result.add(new Material(recipe.primaryOutput, run.primaryPerBatch(), recipe.outputChance < 10000));
        for (var extra : recipe.extraOutputs)
            if (extra.count > 0 && !recipe.primaryOutput.equals(extra.item))
                result.add(new Material(extra.item, extra.count, false));
        return new Contents(false, result);
    }

    private static List<Material> observed(List<MachineReading.Content> values, ItemKey primary) {
        var counts = new LinkedHashMap<ItemKey, Integer>();
        for (var value : values) counts.merge(value.key(), value.amount(),
                (a, b) -> (int) Math.min(Integer.MAX_VALUE, (long) a + b));
        var result = new ArrayList<Material>();
        if (primary != null && counts.containsKey(primary)) result.add(new Material(primary, counts.remove(primary), false));
        counts.forEach((key, amount) -> result.add(new Material(key, amount, false)));
        return result;
    }

    static boolean hasClock(MachineReading reading) {
        if (reading == null) return false;
        var w = reading.work();
        return w.progress() != null && w.total() != null && w.progress() >= 0 && w.progress() < w.total();
    }

    static ProductionWork capture(ActiveMachineRun run, WorldStation station, MachineReading reading,
                                  boolean measured, int amount, long working) {
        var stage = run.stage;
        int received = Math.max(0, run.collectedOutput), goal = stage.expectedOutputCount;
        int parallel = run.controllerCount();
        boolean certain = stage.recipe.outputChance == 10000 && !stage.recipe.hasChancedInputs()
                && !stage.recipe.isTreeFarm() && !run.chancedShortfall;
        // Batches are recipe executions, not items. Only matching controller output
        // can demonstrate internal parallelism. A machine's configured maximum cannot.
        long rounds = rounds(run, amount);
        double cycle = WorldStation.estimateDurationTicksOn(station, stage.recipe, 1) * 50.0;
        double total = WorkshopTiming.duration(stage, run.assignedStation, parallel) * 50.0;
        double elapsed = -1;
        if (hasClock(reading)) {
            // GT already applied overclocking to the recipe ticks.
            cycle = reading.work().total() * 50.0;
            elapsed = reading.work().progress() * 50.0;
            total = cycle * rounds;
        } else if (rounds < (stage.batches + parallel - 1L) / parallel) {
            total = Math.min(total, cycle * rounds);
        }
        // JobTiming already normalizes controller ticks. Receipts and observed work overlap.
        // A fast partial pickup can refine remaining time, never the total printed on the bar.
        long left = -1;
        double fraction = -1;
        if (certain && goal > received && working > 0 && working * 50.0 < total) {
            fraction = Math.max((double) received / goal, working * 50.0 / total);
            double full = total / 50;
            if (received > 0) full = Math.min(full, working * ((double) goal / received));
            left = Math.max(1, Math.round(full * (1 - fraction)));
        }
        return new ProductionWork(System.identityHashCode(run), stage.stageIndex, run.observedActiveControllers(),
                received, goal, stage.batches,
                inputs(run, reading), outputs(run, reading), cycle, total, elapsed,
                reading == null ? 0 : reading.observedMs(), measured, fraction, left, inputs(run, null), outputs(run, null),
                stock(station, reading), false);
    }

    private static Contents stock(WorldStation station, MachineReading reading) {
        var ports = WorkshopObservations.get();
        var output = ports.portStock(station, true, 0);
        var input = ports.portStock(station, false, 0);
        if (output.isEmpty() && input.isEmpty() && reading == null) return null;
        var items = observed(input.isEmpty() && reading != null ? reading.inputs() : input, null);
        items.addAll(observed(output.isEmpty() && reading != null ? reading.outputs() : output, null));
        return items.isEmpty() ? null : new Contents(true, items);
    }

    public boolean current(long now) {
        if (observedMs == 0) return true;
        long age = now - observedMs;
        return age >= 0 && age <= MachineReading.VALID_MS && (!estimated || age + elapsedMs < cycleMs);
    }

    /** Advance at recipe speed only after two increasing samples. Wait for GT to start the next cycle. */
    public double elapsed(long now) {
        if (elapsedMs < 0 || !current(now)) return -1;
        return advancing ? Math.min(cycleMs - 1, elapsedMs + (now - observedMs)) : elapsedMs;
    }
}
