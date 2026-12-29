package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.world.StationType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
import java.util.function.Predicate;

/**
 * 固化器的模具拔出前，最后一个单元可能多做几粒。它们已经用掉本单的熔液，
 * 只能抵扣本单相同配方尚未开工的部分，不能在下一批再次要求这份熔液。
 */
final class SolidifierSurplus {
    private record Form(String recipe, ItemKey output, ItemKey fluid, int perItem, int circuit, List<ItemKey> tools) {}

    private final Map<Form, Integer> extra = new HashMap<>();

    private static Form form(PlannedStage stage) {
        var recipe = stage.recipe;
        if (stage.station == null || stage.station.type != StationType.GT_SINGLEBLOCK
                || !"gt.recipe.fluidsolidifier".equals(recipe.machineId)
                || recipe.primaryOutput.isFluid() || recipe.primaryOutputCount != 1
                || recipe.outputChance < 10000 || !recipe.extraOutputs.isEmpty()
                || stage.batches <= 0 || stage.batches != stage.expectedOutputCount
                || stage.consumedInputs.size() != 1) return null;
        var input = stage.consumedInputs.entrySet().iterator().next();
        if (!input.getKey().isFluid() || input.getValue() <= 0 || input.getValue() % stage.batches != 0) return null;
        return new Form(recipe.recipeId, recipe.primaryOutput, input.getKey(),
                input.getValue() / stage.batches, recipe.requiredCircuit, stage.requiredTools);
    }

    void record(ActiveMachineRun run) {
        if (!run.isDirectSolidifier() || !run.canReleaseStation()) return;
        int expected = run.stage.expectedOutputCount;
        if (run.collectedOutput <= expected) return;
        Form form = form(run.stage);
        if (form == null) return;
        // 以实际投液量为上限，避免把背包原有库存或机器常驻供液算作本单多做的数量。
        int funded = run.getPouredInputFluidMb(form.fluid().getFluidName()) / form.perItem();
        // 机内几升底液也可能凑够额外一炉。只有收货数与扣液量同时核实才能计入。
        int surplus = run.extraCastItems() > 0 ? run.extraCastItems() : Math.min(run.collectedOutput, funded) - expected;
        if (surplus > 0) extra.merge(form, surplus, Integer::sum);
    }

    /** 保留原计划、阶段编号和依赖关系。只为本次执行复制被抵扣过的阶段。 */
    ProductionPlan apply(ProductionPlan plan, Predicate<PlannedStage> ready, IntConsumer satisfied) {
        if (extra.isEmpty()) return plan;
        List<PlannedStage> updated = null;
        for (PlannedStage stage : plan.stages) {
            if (extra.isEmpty()) break;
            Form form = form(stage);
            if (form == null || !extra.containsKey(form) || !ready.test(stage)) continue;
            int available = extra.remove(form);
            int remaining = stage.batches - available;
            if (remaining <= 0) {
                if (remaining < 0) extra.put(form, -remaining);
                satisfied.accept(stage.stageIndex);
                continue;
            }
            if (updated == null) updated = new ArrayList<>(plan.stages);
            updated.set(stage.stageIndex, new PlannedStage(stage.stageIndex, stage.recipe, stage.station,
                    remaining, remaining, Map.of(form.fluid(), remaining * form.perItem()),
                    stage.requiredTools, stage.dependsOn));
        }
        return updated == null ? plan : ProductionPlan.ok(plan.target, plan.targetCount, updated,
                plan.baseResourcesUsed, plan.initialStockSnapshot, plan.rootTree, plan.fluidCellBootstrapStageIndex);
    }
}
