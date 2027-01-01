package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.IntPredicate;

/** 原地缩减还未派发的批次，保留工序编号、正在运行的机器和它们已经收到的材料。 */
record PausedPlan(ProductionPlan plan, Map<Integer, Integer> supplied, Set<Integer> skipped) {
    static PausedPlan reduce(ProductionPlan plan, Map<ItemKey, Integer> additions, IntPredicate untouched) {
        var stock = new LinkedHashMap<>(additions);
        var supplied = new LinkedHashMap<Integer, Integer>();
        var skipped = new LinkedHashSet<Integer>();
        var stages = new ArrayList<>(plan.stages);
        int[] saved = new int[stages.size()];
        // 从成品往原料走。取消一批热锭后，也取消这批才需要的上游原料。
        for (int i = stages.size() - 1; i >= 0; i--) {
            PlannedStage s = stages.get(i);
            var recipe = s.recipe;
            var product = recipe.primaryOutput;
            int available = stock.getOrDefault(product, 0);
            if (available <= 0 && saved[i] <= 0) continue;
            if (!untouched.test(i) || plan.isProduct(product) || i <= plan.fluidCellBootstrapStageIndex
                    || recipe.isTinkersSmelteryRecipe() || product.isSmelteryFluid()
                    || s.batches <= 0 || s.expectedOutputCount <= 0) continue;
            // 其他分支还指着这份副产物，不能因为主产物够了就把副产物也算出来。
            if (neededExtra(plan, s, stages, skipped)) continue;
            int unsupplied = Math.max(0, s.expectedOutputCount - saved[i]);
            int need = Math.max(0, unsupplied - available);
            int left = 0;
            if (need > 0) {
                if (recipe.outputChance != 10000 || recipe.hasChancedInputs()
                        || (long) recipe.primaryOutputCount * s.batches != s.expectedOutputCount) continue;
                left = 1 + (need - 1) / recipe.primaryOutputCount;
                if (left >= s.batches) continue;
            }
            int output = left * recipe.primaryOutputCount;
            int provided = Math.max(0, unsupplied - output);
            if (provided > 0) {
                stock.put(product, available - provided);
                supplied.put(i, provided);
            }
            var inputs = ProductionPlan.scaleStageInputsForBatches(s, left);
            if (left == 0) skipped.add(i);
            else stages.set(i, new PlannedStage(i, recipe, s.station, left, output, inputs, s.requiredTools, s.dependsOn));
            var released = new LinkedHashMap<>(s.consumedInputs);
            inputs.forEach((key, count) -> released.merge(key, -count, Integer::sum));
            // 同一种材料可能由数个上游批次供应。释放的数量只分配一次，已投产的批次原样保留。
            for (int dep : s.dependsOn) {
                if (dep < 0 || dep >= i || !untouched.test(dep)) continue;
                var parent = stages.get(dep);
                var key = parent.recipe.primaryOutput;
                int cut = Math.min(released.getOrDefault(key, 0), parent.expectedOutputCount - saved[dep]);
                if (cut <= 0) continue;
                saved[dep] += cut;
                released.merge(key, -cut, Integer::sum);
            }
        }
        if (supplied.isEmpty()) return new PausedPlan(plan, Map.of(), Set.of());
        return new PausedPlan(ProductionPlan.ok(plan.target, plan.targetCount, stages, plan.baseResourcesUsed,
                plan.initialStockSnapshot, plan.rootTree, plan.fluidCellBootstrapStageIndex), supplied, skipped);
    }

    private static boolean neededExtra(ProductionPlan plan, PlannedStage source,
                                       java.util.List<PlannedStage> stages, Set<Integer> skipped) {
        for (var extra : source.recipe.extraOutputs) {
            if (plan.isProduct(extra.item)) return true;
            for (var stage : stages)
                if (!skipped.contains(stage.stageIndex) && stage.dependsOn.contains(source.stageIndex)
                        && stage.consumedInputs.containsKey(extra.item)) return true;
        }
        return false;
    }
}
