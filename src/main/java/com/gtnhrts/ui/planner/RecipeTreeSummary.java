package com.gtnhrts.ui.planner;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 按整单汇总。折叠分支或只看缺料时，底部清单仍显示同一份用量。 */
public final class RecipeTreeSummary {
    /** 需从外部备齐的原料和工具，含已知缺口。 */
    public final Map<ItemKey, Integer> materials;
    /** 中间工序预计生产的数量，包含整批多做的部分。 */
    public final Map<ItemKey, Integer> intermediates;
    /** 下单数量，不能把一批多出的成品算入目标。 */
    public final Map<ItemKey, Integer> products;
    /** 规划器已查明的物料缺口，工作站缺失单独在树上提示。 */
    public final Map<ItemKey, Integer> missing;
    /** 各类工作站的加工批数。 */
    public final Map<String, Integer> machines;
    /** 同型号机器汇总到一个格子。台数按实际站点去重，不把加工批数当成台数。 */
    public final List<StationUse> stations;

    public record StationUse(RecipeStep recipe, WorldStation station, int count, int batches) {
        public boolean missing() { return station == null && !ProductionPlanner.canRunByHand(recipe.kind); }
    }

    private record Model(String map, int tier, int meta, String name) {}
    private static final class Uses {
        final Map<String, Integer> runs = new LinkedHashMap<>();
        final Map<Model, StationUse> models = new LinkedHashMap<>();
        final Map<Model, Set<BlockPos3>> locations = new HashMap<>();

        void include(RecipeStep recipe, WorldStation station, int batches) {
            add(runs, recipe.machineId, batches);
            var key = station == null ? new Model(recipe.machineId, recipe.minTier, -1, null)
                    : new Model(station.machineId, station.tier, station.metaTileId, station.displayName);
            int count = station != null && locations.computeIfAbsent(key, ignored -> new HashSet<>())
                    .add(station.getTelemetryPos()) ? 1 : 0;
            models.merge(key, new StationUse(recipe, station, count, batches), (a, b) ->
                    new StationUse(a.recipe, a.station, a.count + b.count,
                            (int) Math.min(Integer.MAX_VALUE, (long) a.batches + b.batches)));
        }
    }

    public static RecipeTreeSummary from(ProductionPlan plan) {
        return new RecipeTreeSummary(plan);
    }

    private RecipeTreeSummary(ProductionPlan plan) {
        Map<ItemKey, Integer> inputs = new LinkedHashMap<>();
        Map<ItemKey, Integer> parts = new LinkedHashMap<>();
        Map<ItemKey, Integer> gaps = new LinkedHashMap<>();
        var uses = new Uses();
        if (plan.success) {
            // 按实际工序的执行顺序抵扣前序产物和返还容器。
            Map<ItemKey, Integer> produced = new HashMap<>();
            Set<ItemKey> tools = new HashSet<>();
            ItemKey output = plan.rootTree == null ? plan.target : plan.rootTree.item;
            for (ProductionPlan.PlannedStage stage : plan.stages) {
                for (ItemKey tool : stage.requiredTools) {
                    if (tools.add(tool)) require(inputs, produced, tool, 1);
                }
                stage.consumedInputs.forEach((item, count) -> require(inputs, produced, item, count));
                RecipeStep step = stage.recipe;
                uses.include(step, stage.station, stage.batches);
                if (!step.primaryOutput.equals(output) && !(plan.rootTree != null && plan.rootTree.isKitRoot()
                        && plan.isProduct(step.primaryOutput))) add(parts, step.primaryOutput, stage.expectedOutputCount);
                add(produced, step.primaryOutput, stage.expectedOutputCount);
                // 概率配方可能多备了几批原料，副产物只按计划产量折算。
                int batches = stage.expectedOutputCount / step.primaryOutputCount;
                for (RecipeStep.ItemAmount extra : step.extraOutputs) {
                    add(produced, extra.item, (long) extra.count * batches);
                }
            }
        } else {
            collectRoute(plan.rootTree, true, inputs, parts, uses);
            // 缺料诊断已经扣除了前序余料，并把多个工序共用的工具合并为一件。
            for (ProductionPlan.MissingRequirement gap : plan.missing) {
                if (gap.stationMissing || gap.item == null) continue;
                add(gaps, gap.item, gap.missingCount);
                if (plan.hasFailedRoute()) add(inputs, gap.item, gap.missingCount);
            }
        }
        this.materials = Collections.unmodifiableMap(inputs);
        this.intermediates = Collections.unmodifiableMap(parts);
        this.products = plan.products;
        this.missing = Collections.unmodifiableMap(gaps);
        this.machines = Collections.unmodifiableMap(uses.runs);
        this.stations = List.copyOf(uses.models.values());
    }

    private static void collectRoute(RecipeTreeNode node, boolean root, Map<ItemKey, Integer> inputs,
                                     Map<ItemKey, Integer> parts, Uses uses) {
        if (node == null) return;
        if (!root) {
            add(inputs, node.item, node.fromStockCount);
            add(parts, node.item, node.craftedCount);
        }
        if (node.recipe != null) uses.include(node.recipe, node.station, node.batches);
        for (RecipeTreeNode child : node.children) collectRoute(child, node.isKitRoot(), inputs, parts, uses);
    }

    // 先用已完成工序的产物和返还容器。后面才产出的东西不能抵扣前面开工时的用量。
    private static void require(Map<ItemKey, Integer> inputs, Map<ItemKey, Integer> produced, ItemKey item, int count) {
        int ready = produced.getOrDefault(item, 0);
        if (ready > 0) produced.put(item, Math.max(0, ready - count));
        add(inputs, item, count - ready);
    }

    private static <K> void add(Map<K, Integer> totals, K key, long count) {
        if (count > 0) totals.put(key, (int) Math.min(Integer.MAX_VALUE, count + totals.getOrDefault(key, 0)));
    }
}
