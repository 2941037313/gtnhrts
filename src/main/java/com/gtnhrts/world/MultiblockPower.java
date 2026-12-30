package com.gtnhrts.world;

import com.gtnhrts.production.recipe.RecipeStep;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/** 按 GT5U 普通能源仓计算配方功率。控制器列表和客户端结构扫描可能指向同一个仓。 */
final class MultiblockPower {
    private final Set<BlockPos3> positions = new HashSet<>();
    private long voltageSum;
    private long workingAmps;

    void add(BlockPos3 pos, long voltage, long amps) {
        if (pos == null || voltage <= 0 || amps <= 0 || !positions.add(pos)) return;
        if (positions.size() == 1) hatchVoltage = voltage;
        else if (hatchVoltage != voltage) hatchVoltage = -1;
        voltageSum += Math.min(Integer.MAX_VALUE, voltage);
        workingAmps += Math.min(Integer.MAX_VALUE, amps);
    }

    /**
     * 工业高炉底层为 b~b / bbb / bbb。两个控制器可以同时使用共墙上的能源仓，
     * 不按离哪个控制器更近来分配。只查本炉的 8 个底座位置，物流仓仍单独判定归属。
     */
    static void visitBlastFurnaceBase(BlockPos3 controller, int backX, int backZ, Consumer<BlockPos3> visit) {
        if (Math.abs(backX) + Math.abs(backZ) != 1) return;
        for (int depth = 0; depth <= 2; depth++) {
            for (int side = -1; side <= 1; side++) {
                if (depth == 0 && side == 0) continue;
                visit.accept(controller.offset(backX * depth - backZ * side, 0, backZ * depth + backX * side));
            }
        }
    }

    boolean needsScan() {
        return positions.size() < 2;
    }

    long voltageSum() { return voltageSum; }

    /** Only uniform hatches have a meaningful common voltage. */
    private long hatchVoltage;

    java.util.List<String> withSupply(java.util.List<String> tags) {
        String label = supplyLabel();
        if (label.isEmpty()) return tags;
        var result = new java.util.ArrayList<>(tags);
        result.add("gt:supply=" + label);
        return result;
    }

    String supplyLabel() {
        if (positions.isEmpty() || hatchVoltage <= 0) return "";
        long amps = positions.size() == 1 ? 1 : workingAmps;
        return amps + "A " + com.gtnhrts.production.recipe.StationDiagnostics.tierName(RecipeStep.euToTier(hatchVoltage));
    }

    int processingTier() {
        if (positions.isEmpty()) return 1;
        // MTEMultiBlockBase 对单个普通能源仓只给 1A。双 LV 仓为 32V × 4A，可跑 MV。
        long voltage = voltageSum / positions.size();
        long amps = positions.size() == 1 ? 1 : workingAmps;
        long power = voltage * Math.min(amps, Integer.MAX_VALUE);
        // 机器能力向下取整，三个普通 LV 仓的 192 EU/t 仍达不到 HV。
        int tier = 0;
        if (power >= RecipeStep.MAX_TIER_VOLTAGE) return 14;
        while (power >= (32L << (2 * tier))) tier++;
        return tier;
    }

    int blastFurnaceHeat(int measured, int coilHeat) {
        if (measured > 0) return measured;
        if (coilHeat <= 0 || positions.isEmpty()) return 0;
        // 工业高炉用输入电压之和计算温度加成，和配方可用的功率分开计算。
        return coilHeat + 100 * (RecipeStep.euToTier(voltageSum) - 2);
    }
}
