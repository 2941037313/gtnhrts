package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Split a consumer's work, never a running producer's load. The queue and its saved recipes stay intact. */
final class ProductionPipeline {
    private record Delivery(int consumer, int quantity) {}
    private final Map<Integer, Map<Integer, Integer>> required = new LinkedHashMap<>();
    private final Map<Integer, List<Delivery>> deliveries = new LinkedHashMap<>();

    /** All numbers are cumulative receipts from a particular upstream run, not estimates or visible stock. */
    boolean ready(PlannedStage stage, boolean[] completed, Map<Integer, ActiveMachineRun> running) {
        if (stage.dependsOn.isEmpty()) return true;
        var amounts = required.get(stage.stageIndex);
        for (int dep : stage.dependsOn) {
            if (dep < 0 || dep >= completed.length || completed[dep]) continue;
            if (amounts == null || !amounts.containsKey(dep)) return false;
            var source = running.get(dep);
            if (source == null || source.collectedOutput < amounts.get(dep)) return false;
        }
        return true;
    }

    void schedule(ProductionPlan plan, boolean[] completed, Map<Integer, ActiveMachineRun> running,
                  BlockPos3 feet, long tick) {
        for (var source : running.values()) {
            var requests = deliveries.get(source.stage.stageIndex);
            if (requests == null || source.pickup.due() <= tick) continue;
            for (var request : requests) {
                if (completed[request.consumer] || running.containsKey(request.consumer)
                        || request.quantity <= source.collectedOutput) continue;
                var next = plan.stages.get(request.consumer);
                // Do not bring a hot load out early while a different ingredient is still being made.
                long ready = source.pickup.readyAt(source, request.quantity, tick);
                for (int dep : next.dependsOn) {
                    if (dep == source.stage.stageIndex || completed[dep]) continue;
                    var other = running.get(dep);
                    var amount = required.get(request.consumer).get(dep);
                    if (other == null || amount == null) {
                        ready = Long.MAX_VALUE;
                        break;
                    }
                    ready = Math.max(ready, other.pickup.readyAt(other, amount, tick));
                }
                source.pickup.delivery(source, next, ready, running.values(), feet, tick);
                break;
            }
        }
    }

    ProductionPlan prepare(ProductionPlan plan) {
        if (!plan.success || plan.stages.size() < 2) return plan;
        int[] users = new int[plan.stages.size()];
        for (var stage : plan.stages) {
            for (int dep : stage.dependsOn) {
                if (dep < 0 || dep >= stage.stageIndex) return plan;
                var output = plan.stages.get(dep).recipe.primaryOutput;
                if (stage.consumedInputs.containsKey(output)) users[dep]++;
            }
        }
        var out = new ArrayList<PlannedStage>();
        var parts = new ArrayList<List<PlannedStage>>();
        int bootstrap = plan.fluidCellBootstrapStageIndex;
        for (var stage : plan.stages) {
            var deps = new LinkedHashSet<Integer>();
            var supplies = new LinkedHashMap<ItemKey, List<PlannedStage>>();
            for (int dep : stage.dependsOn) {
                for (var part : parts.get(dep)) deps.add(part.stageIndex);
                var producer = plan.stages.get(dep);
                var product = producer.recipe.primaryOutput;
                if (users[dep] == 1 && canSupply(producer) && stage.consumedInputs.containsKey(product)
                        && stage.station != null && !stage.station.pos.equals(producer.station.pos)
                        && producer.recipe.extraOutputs.stream().noneMatch(x -> stage.consumedInputs.containsKey(x.item)))
                    supplies.computeIfAbsent(product, k -> new ArrayList<>()).addAll(parts.get(dep));
            }
            int start = out.size();
            int extra = ProductionPlanner.MAX_RAW_STAGES - plan.stages.size() - (start - stage.stageIndex);
            if (!supplies.isEmpty() && stage.stageIndex > plan.fluidCellBootstrapStageIndex
                    && extra > 0 && canSplit(stage)) {
                // A shared lot or surplus with an ambiguous allocation retains its original dependency.
                supplies.entrySet().removeIf(e -> e.getValue().stream().mapToLong(s -> s.expectedOutputCount).sum()
                        != stage.consumedInputs.get(e.getKey()));
                if (!supplies.isEmpty()) split(stage, supplies, deps, out, extra);
            }
            if (out.size() == start) {
                out.add(new PlannedStage(start, stage.recipe, stage.station, stage.batches, stage.expectedOutputCount,
                        stage.consumedInputs, stage.requiredTools, deps));
            }
            parts.add(List.copyOf(out.subList(start, out.size())));
        }
        return out.size() == plan.stages.size() ? plan : ProductionPlan.ok(plan.target, plan.targetCount, out,
                plan.baseResourcesUsed, plan.initialStockSnapshot, plan.rootTree, bootstrap);
    }

    // The producer stays intact. A mould, catalyst or returnable container stays with that run.
    // A random yield can release a delivery only by actual receipts, never by the number of rolls.
    private static boolean canSupply(PlannedStage stage) {
        return stage.station != null && stage.recipe.kind == RecipeStep.Kind.GT_MACHINE
                && stage.batches > 0 && stage.recipe.primaryOutputCount > 0 && stage.expectedOutputCount > 0
                && !stage.recipe.primaryOutput.isSmelteryFluid() && !stage.recipe.primaryOutput.isWaterOrConcreteBucket()
                && !stage.consumedInputs.containsKey(stage.recipe.primaryOutput);
    }

    private static boolean canSplit(PlannedStage stage) {
        var recipe = stage.recipe;
        if (!canSupply(stage)
                || recipe.outputChance != 10000 || recipe.hasChancedInputs() || !stage.requiredTools.isEmpty()
                || !recipe.controllerItems().isEmpty() || recipe.inventoryOnlyContainer() != null
                || (long) recipe.primaryOutputCount * stage.batches != stage.expectedOutputCount) return false;
        for (var entry : stage.consumedInputs.entrySet()) {
            var key = entry.getKey();
            if (key.isSmelteryFluid() || key.isWaterOrConcreteBucket() || key.equals(recipe.primaryOutput)
                    || entry.getValue() <= 0 || entry.getValue() % stage.batches != 0) return false;
        }
        return true;
    }

    private void split(PlannedStage stage, Map<ItemKey, List<PlannedStage>> supplies, Set<Integer> deps,
                       List<PlannedStage> result, int extra) {
        int size = deliverySize(stage, supplies, extra);
        if (size >= stage.batches) return;
        var fixed = new LinkedHashSet<>(deps);
        for (var sources : supplies.values()) for (var source : sources) fixed.remove(source.stageIndex);
        for (int offset = 0; offset < stage.batches;) {
            int count = Math.min(stage.batches - offset, size);
            var inputs = new LinkedHashMap<ItemKey, Integer>();
            var needs = new LinkedHashMap<Integer, Integer>();
            for (var entry : stage.consumedInputs.entrySet()) {
                var key = entry.getKey();
                int unit = entry.getValue() / stage.batches;
                inputs.put(key, count * unit);
                if (!supplies.containsKey(key)) continue;
                // Intersect this slice with the actual producer lots, including a recipe spanning two lots.
                int skip = offset * unit, end = (offset + count) * unit;
                for (var source : supplies.get(key)) {
                    if (skip < source.expectedOutputCount)
                        needs.put(source.stageIndex, Math.min(end, source.expectedOutputCount));
                    skip -= source.expectedOutputCount;
                    end -= source.expectedOutputCount;
                    if (end <= 0) break;
                }
            }
            int index = result.size();
            var dependencies = new LinkedHashSet<>(fixed);
            dependencies.addAll(needs.keySet());
            result.add(new PlannedStage(index, stage.recipe, stage.station, count, count * stage.recipe.primaryOutputCount,
                    inputs, stage.requiredTools, dependencies));
            required.put(index, needs);
            needs.forEach((dep, quantity) -> deliveries.computeIfAbsent(dep, k -> new ArrayList<>())
                    .add(new Delivery(index, quantity)));
            offset += count;
        }
    }

    private static int deliverySize(PlannedStage stage, Map<ItemKey, List<PlannedStage>> supplies, int extra) {
        long size = stage.batches;
        long downstream = Math.max(1, WorkshopTiming.duration(stage, stage.station, 1) / stage.batches);
        for (var entry : supplies.entrySet()) {
            int per = stage.consumedInputs.get(entry.getKey()) / stage.batches;
            var first = entry.getValue().get(0);
            long time = Math.max(1, WorkshopTiming.duration(first, first.station, 1) / first.batches);
            long production = Math.max(1L, time * per / first.recipe.primaryOutputCount);
            long trip = BatchPickup.trip(stage.station.pos, first.station.pos, stage.station.pos);
            // A fast receiver can wait for larger lots. Feed a slow receiver sooner, then let it run.
            long window = Math.max(400L, trip * (production > downstream ? 8 : 4));
            long batches = Math.max(production > downstream ? 16 : 8, (window + production - 1) / production);
            var space = OutputSpace.estimate(first.recipe, first.recipe.primaryOutputCount,
                    com.gtnhrts.world.WorkshopObservations.get().outletSizes(first.station));
            long capacity = space.measured() ? space.batches()
                    : BatchPickup.waveCapacity(first.recipe, first.recipe.primaryOutputCount);
            long output = capacity * first.recipe.primaryOutputCount;
            long amount = entry.getKey().isFluid() ? stage.station.inputFluidVolume(16000)
                    : ProductionPlanner.estimateMaxStackSize(entry.getKey());
            size = Math.min(size, Math.min(batches, Math.max(1, Math.min(output, amount) / per)));
        }
        if (size >= stage.batches || stage.batches < 8) return stage.batches;
        // Do not create tiny one-use container remainders, or expand one order into thousands of steps.
        int unit = stage.recipe.primaryOutput.isFluid() ? 1000 / gcd(1000, stage.recipe.primaryOutputCount) : 1;
        for (var entry : stage.consumedInputs.entrySet()) if (entry.getKey().isFluid()) {
            int multiple = 1000 / gcd(1000, entry.getValue() / stage.batches);
            unit = unit / gcd(unit, multiple) * multiple;
        }
        size = Math.max(size, 1L + (stage.batches - 1) / Math.min(128, extra + 1));
        return (int) Math.min(stage.batches, ((size + unit - 1) / unit) * unit);
    }

    private static int gcd(int a, int b) {
        while (b != 0) { int r = a % b; a = b; b = r; }
        return a;
    }
}
