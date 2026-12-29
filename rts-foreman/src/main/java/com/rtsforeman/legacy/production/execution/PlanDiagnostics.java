package com.rtsforeman.legacy.production.execution;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.production.recipe.RecipeStep;
import com.rtsforeman.legacy.production.recipe.RecipeTreeNode;
import com.rtsforeman.legacy.world.WorldStation;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.StringJoiner;

/** 直接读失败当时的计划。保留树的父子关系和调度器的工序依赖，不能用重算后的路线代替。 */
final class PlanDiagnostics {
    private PlanDiagnostics() {}

    static String item(ItemKey key) {
        if (key == null) return "?";
        return key.displayName + " [" + key.canonicalKey() + "]";
    }

    static String quantities(Map<ItemKey, Integer> amounts) {
        var text = new StringJoiner(", ", "{", "}");
        amounts.forEach((key, amount) -> text.add(item(key) + " ×" + amount + (key.isFluid() ? " L" : "")));
        return text.toString();
    }

    private static String station(WorldStation station) {
        if (station == null) return "-";
        return station.displayName + "@" + station.pos + " tier=" + station.tier
                + (station.isBlastFurnace() ? " 炉温=" + station.heatCapacity + "K" : "");
    }

    private static String recipe(RecipeStep step) {
        if (step == null) return "-";
        StringBuilder text = new StringBuilder().append(step.kind).append(" id=").append(step.recipeId)
                .append(" map=").append(step.machineId).append(" tier=").append(step.minTier)
                .append(" duration=").append(step.durationTicks).append("t");
        if (step.requiredCircuit >= 0) text.append(" circuit=").append(step.requiredCircuit);
        if (step.requiredHeat > 0) text.append(" heat=").append(step.requiredHeat).append("K");
        if (step.requiresCleanroom) text.append(" cleanroom");
        if (step.outputChance < 10000) text.append(" chance=").append(step.outputChance).append("/10000");
        var inputs = new StringJoiner(", ", "[", "]");
        boolean grid = step.shaped && step.craftingGrid != null && !step.craftingGrid.isEmpty();
        for (var spec : grid ? step.craftingGrid : step.inputs) {
            if (spec == null) inputs.add("-");
            else if (spec.isProgrammedCircuit) inputs.add("电路#" + spec.circuitNumber);
            else inputs.add(spec.label + " ×" + spec.count + (spec.nonConsumed ? " (不消耗)" : ""));
        }
        text.append(grid ? " 配方格=" : " 单次需求=").append(inputs);
        text.append(" 单次产出=").append(item(step.primaryOutput)).append(" ×").append(step.primaryOutputCount);
        for (var byproduct : step.extraOutputs) {
            text.append(" 副产物=").append(item(byproduct.item)).append(" ×").append(byproduct.count);
        }
        return text.toString();
    }

    private record Node(RecipeTreeNode value, int parent, int depth) {}

    static String describe(ProductionPlan plan, boolean[] done, java.util.Set<Integer> running) {
        StringBuilder text = new StringBuilder("订单 ").append(item(plan.target)).append(" ×").append(plan.targetCount)
                .append(" 规划=").append(plan.success ? "成功" : "失败").append(" ").append(plan.summary).append('\n');
        if (plan.routeDiagnosticNote != null && !plan.routeDiagnosticNote.isBlank()) {
            text.append("路线提示 ").append(plan.routeDiagnosticNote).append('\n');
        }
        for (var missing : plan.missing) {
            text.append(missing.stationMissing ? "缺少工作站 " : "缺料 ").append(item(missing.item))
                    .append(" ×").append(missing.missingCount).append(" ").append(missing.reason).append('\n');
        }
        text.append(plan.success ? "配方树" : "诊断配方树（未执行）")
                .append("（节点号、父节点、需求、库存抵扣、前序供给、本次生产）\n");
        var stack = new ArrayDeque<Node>();
        if (plan.rootTree == null) text.append("  当前计划没有生成树，见工序与缺料记录\n");
        else stack.push(new Node(plan.rootTree, 0, 0));
        int sequence = 0;
        while (!stack.isEmpty()) {
            var next = stack.pop();
            var node = next.value;
            int id = ++sequence;
            text.append("  ".repeat(Math.min(24, next.depth))).append('#').append(id)
                    .append(" parent=").append(next.parent).append(' ').append(item(node.item))
                    .append(" need=").append(node.requiredCount).append(" stock=").append(node.fromStockCount)
                    .append(" earlier=").append(node.fromEarlierStages).append(" make=").append(node.craftedCount);
            if (node.missing) text.append(" [缺失]");
            if (node.catalyst) text.append(" [催化剂]");
            if (node.hasUnverifiedBranch) text.append(" [未核实]");
            if (node.recipe != null) text.append(" batches=").append(node.batches).append(' ')
                    .append(recipe(node.recipe)).append(" 工作站=").append(station(node.station));
            if (node.statusNote != null && !node.statusNote.isBlank()) text.append(" ").append(node.statusNote);
            text.append('\n');
            for (int i = node.children.size() - 1; i >= 0; i--) {
                stack.push(new Node(node.children.get(i), id, next.depth + 1));
            }
        }
        text.append("工序及依赖（序号从 1 开始）\n");
        for (var stage : plan.stages) {
            int i = stage.stageIndex;
            String status = done != null && i >= 0 && i < done.length && done[i] ? "完成"
                    : running.contains(i) ? "执行中" : "待执行";
            text.append("  #").append(i + 1).append(' ').append(status).append(" 依赖=")
                    .append(stage.dependsOn.stream().map(index -> index + 1).toList())
                    .append(" 计划站点=").append(station(stage.station)).append(" 批次=").append(stage.batches)
                    .append(" 估时=").append(stage.estimatedDurationTicks()).append("t")
                    .append(" 目标产量=").append(stage.expectedOutputCount).append(' ').append(recipe(stage.recipe))
                    .append("\n    总投料=").append(quantities(stage.consumedInputs))
                    .append(" 工具=").append(stage.requiredTools.stream().map(PlanDiagnostics::item).toList()).append('\n');
        }
        return text.toString();
    }
}
