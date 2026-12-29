package com.rtsforeman.legacy.world;

import com.rtsforeman.legacy.building.power.EnergyPort;
import com.rtsforeman.legacy.building.power.MultiblockEnergy;
import com.rtsforeman.legacy.building.power.PowerDirs;
import com.rtsforeman.legacy.production.recipe.RecipeStep;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** 按 GT5U 普通能源仓计算配方功率。控制器列表和客户端结构扫描可能指向同一个仓。 */
final class MultiblockPower {
    private final Set<BlockPos3> positions = new HashSet<>();
    private final List<EnergyPort> ports = new ArrayList<>();
    private long voltageSum;
    private long workingAmps;

    void add(BlockPos3 pos, long voltage, long amps) {
        add(pos, voltage, amps, PowerDirs.ALL);
    }

    /** 同 {@link #add(BlockPos3, long, long)}，并记录该仓可接线的面（探针从 GT isInputFacing 导出）。 */
    void add(BlockPos3 pos, long voltage, long amps, int acceptMask) {
        if (pos == null || voltage <= 0 || amps <= 0 || !positions.add(pos)) return;
        long v = Math.min(Integer.MAX_VALUE, voltage);
        long a = Math.min(Integer.MAX_VALUE, amps);
        voltageSum += v;
        workingAmps += a;
        ports.add(EnergyPort.input(pos, (int) v, (int) a, acceptMask));
    }

    /** P1：逐仓视图（插入顺序、按坐标去重，只含有正 V/A 的能源输入仓）。 */
    List<EnergyPort> energyPorts() {
        return Collections.unmodifiableList(new ArrayList<>(ports));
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

    int processingTier() {
        // 与 S4 P0 的 MultiblockEnergy 共用同一口径：单个普通能源仓只给 1A，双 LV 仓为 32V × 4A → MV。
        return MultiblockEnergy.processingTier(ports);
    }

    int blastFurnaceHeat(int measured, int coilHeat) {
        if (measured > 0) return measured;
        if (coilHeat <= 0) return 1801;
        // 工业高炉用输入电压之和计算温度加成，和配方可用的功率分开计算。
        int voltageTier = positions.isEmpty() ? 2 : RecipeStep.euToTier((int) Math.min(Integer.MAX_VALUE, voltageSum));
        return coilHeat + 100 * (voltageTier - 2);
    }
}
