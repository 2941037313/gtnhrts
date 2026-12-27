package com.gtnhrts.production.recipe;

import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;

/** 单输入槽、单模具固化器。末批扣液后立即阻止下一批启动。 */
public final class SolidifierCycle {
    // 规划时先按单只容器筛选。点击前还须核实实际输入槽的可用空间和容器回填能力。
    public static final int MAX_CELL_MB = 256_000;

    /** 对应 GT MTEBasicMachine.getCapacityForTier。实际开窗后以槽位剩余容量为准。 */
    public static int standardCapacity(WorldStation station) {
        return station == null ? 0 : 8_000 << Math.max(0, Math.min(5, station.tier));
    }

    private static final int MIN_SWITCH_TICKS = 8;
    private static final int MIN_MOLD_TICKS = 20;

    private SolidifierCycle() {}

    public static boolean needsSwitch(WorldStation station, RecipeStep recipe) {
        return WorldStation.estimateDurationTicksOn(station, recipe, 1) < MIN_MOLD_TICKS;
    }

    /** 延迟只影响停机方式。收到末批液位后，用开关可省去取模时的物品移动。 */
    public static boolean preferSwitch(int cycleTicks, int roundTripMs) {
        return cycleTicks < MIN_MOLD_TICKS || roundTripMs < 0 || (long) roundTripMs + 200 >= cycleTicks * 50L;
    }

    /** 调度不能把按单件供料规划的步骤换给不能控量或装不下整罐的机器。 */
    public static boolean canSubstitute(ProductionPlan.PlannedStage stage, WorldStation candidate) {
        if (!canMeter(stage.station, stage.recipe)) return true;
        for (var entry : stage.consumedInputs.entrySet()) {
            var fluid = entry.getKey();
            if (fluid.canMeterFromCell(entry.getValue(), standardCapacity(stage.station))
                    && (!canMeter(candidate, stage.recipe)
                        || !fluid.canMeterFromCell(entry.getValue(), standardCapacity(candidate)))) return false;
        }
        return true;
    }

    public static boolean canMeter(WorldStation station, RecipeStep recipe) {
        if (station == null || station.type != StationType.GT_SINGLEBLOCK || station.solidifierProxy || recipe == null
                || !"gt.recipe.fluidsolidifier".equals(recipe.machineId) || !recipe.supplied().isEmpty()
                || recipe.primaryOutputCount != 1 || recipe.outputChance != 10000 || !recipe.extraOutputs.isEmpty()
                || recipe.hasChancedInputs() || recipe.primaryOutput.isFluid()
                || WorldStation.estimateDurationTicksOn(station, recipe, 1) < MIN_SWITCH_TICKS) return false;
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
