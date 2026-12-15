package com.gtnhrts.world;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.recipe.RecipeStep;

import java.util.HashSet;
import java.util.Set;

/** 按 GT5U 普通能源仓计算配方功率。控制器列表和客户端结构扫描可能指向同一个仓。 */
final class MultiblockPower {
    private final Set<BlockPos3> positions = new HashSet<>();
    private long voltageSum;
    private long workingAmps;

    void add(BlockPos3 pos, long voltage, long amps) {
        if (pos == null || voltage <= 0 || amps <= 0 || !positions.add(pos)) return;
        voltageSum += Math.min(Integer.MAX_VALUE, voltage);
        workingAmps += Math.min(Integer.MAX_VALUE, amps);
    }

    boolean needsScan() {
        return positions.size() < 2;
    }

    int processingTier() {
        if (positions.isEmpty()) return 1;
        // MTEMultiBlockBase 对单个普通能源仓只给 1A。双 LV 仓为 32V × 4A，可跑 MV。
        long voltage = voltageSum / positions.size();
        long amps = positions.size() == 1 ? 1 : workingAmps;
        long power = voltage * Math.min(amps, Integer.MAX_VALUE);
        // 机器能力向下取整，三个普通 LV 仓的 192 EU/t 仍达不到 HV。
        int tier = 0;
        while (tier < 8 && power >= (32L << (2 * tier))) tier++;
        return tier;
    }

    int blastFurnaceHeat(int measured, int coilHeat) {
        if (measured > 0) return measured;
        if (coilHeat <= 0) return 1801;
        // 工业高炉用输入电压之和计算温度加成，和配方可用的功率分开计算。
        int voltageTier = positions.isEmpty() ? 2 : RecipeStep.euToTier((int) Math.min(Integer.MAX_VALUE, voltageSum));
        return coilHeat + 100 * (voltageTier - 2);
    }
}
