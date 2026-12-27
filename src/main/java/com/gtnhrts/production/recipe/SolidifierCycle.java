package com.gtnhrts.production.recipe;

import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;

/** One GT fluid slot and one removable mold. Removing the mold stops the next cycle, not the current one. */
public final class SolidifierCycle {
    public static final int MAX_CELL_MB = 8_000;
    private SolidifierCycle() {}

    /** 调度不能把按单件供料规划的步骤换给无法及时取模的机器。 */
    public static boolean canSubstitute(ProductionPlan.PlannedStage stage, WorldStation candidate) {
        if (!canMeter(stage.station, stage.recipe) || canMeter(candidate, stage.recipe)) return true;
        for (var entry : stage.consumedInputs.entrySet()) {
            if (entry.getKey().canMeterFromCell(entry.getValue())) return false;
        }
        return true;
    }

    public static boolean canMeter(WorldStation station, RecipeStep recipe) {
        if (station == null || station.type != StationType.GT_SINGLEBLOCK || station.solidifierProxy || recipe == null
                || !"gt.recipe.fluidsolidifier".equals(recipe.machineId) || !recipe.supplied().isEmpty()
                || recipe.primaryOutputCount != 1 || recipe.outputChance != 10000 || !recipe.extraOutputs.isEmpty()
                || recipe.hasChancedInputs() || recipe.primaryOutput.isFluid()
                || WorldStation.estimateDurationTicksOn(station, recipe, 1) < 20) return false;
        int molds = 0, liquids = 0;
        for (var input : recipe.inputs) {
            if (input.isProgrammedCircuit || input.alternatives.isEmpty()) return false;
            boolean fluid = input.alternatives.get(0).isFluid();
            if (input.nonConsumed && !fluid) molds++;
            else if (!input.nonConsumed && fluid && input.count > 0) liquids++;
            else return false;
        }
        return molds == 1 && liquids == 1;
    }
}
