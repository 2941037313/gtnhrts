package com.rtsforeman.legacy.ui.planner;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.production.recipe.RecipeStep;
import com.rtsforeman.legacy.production.recipe.RecipeTreeNode;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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

    public static RecipeTreeSummary from(ProductionPlan plan) {
        return new RecipeTreeSummary(plan);
    }

    private RecipeTreeSummary(ProductionPlan plan) {
        Map<ItemKey, Integer> inputs = new LinkedHashMap<>();
        Map<ItemKey, Integer> parts = new LinkedHashMap<>();
        Map<ItemKey, Integer> gaps = new LinkedHashMap<>();
        Map<String, Integer> runs = new LinkedHashMap<>();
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
                add(runs, step.machineId, stage.batches);
                if (!step.primaryOutput.equals(output)) add(parts, step.primaryOutput, stage.expectedOutputCount);
                add(produced, step.primaryOutput, stage.expectedOutputCount);
                // 概率配方可能多备了几批原料，副产物只按计划产量折算。
                int batches = stage.expectedOutputCount / step.primaryOutputCount;
                for (RecipeStep.ItemAmount extra : step.extraOutputs) {
                    add(produced, extra.item, (long) extra.count * batches);
                }
            }
        } else {
            collectRoute(plan.rootTree, true, inputs, parts, runs);
            // 缺料诊断已经扣除了前序余料，并把多个工序共用的工具合并为一件。
            for (ProductionPlan.MissingRequirement gap : plan.missing) {
                if (gap.stationMissing || gap.item == null) continue;
                add(gaps, gap.item, gap.missingCount);
                if (plan.hasFailedRoute()) add(inputs, gap.item, gap.missingCount);
            }
        }
        this.materials = Collections.unmodifiableMap(inputs);
        this.intermediates = Collections.unmodifiableMap(parts);
        this.products = Map.of(plan.target, plan.targetCount);
        this.missing = Collections.unmodifiableMap(gaps);
        this.machines = Collections.unmodifiableMap(runs);
    }

    private static void collectRoute(RecipeTreeNode node, boolean root, Map<ItemKey, Integer> inputs,
                                     Map<ItemKey, Integer> parts, Map<String, Integer> runs) {
        if (node == null) return;
        if (!root) {
            add(inputs, node.item, node.fromStockCount);
            add(parts, node.item, node.craftedCount);
        }
        if (node.recipe != null) add(runs, node.recipe.machineId, node.batches);
        for (RecipeTreeNode child : node.children) collectRoute(child, false, inputs, parts, runs);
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
