package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 多方块能源仓的纯逻辑口径（P1 预备）：与 {@code com.rtsforeman.legacy.world.MultiblockPower.processingTier()}
 * 相同的 GT5U 普通能源仓规则。
 *
 * <ul>
 *   <li>单仓只给 1A（即使该仓标称 2A）：一个 LV 仓（32V×2A）→ 32 EU/t，仍是 LV。</li>
 *   <li>多仓：电压取各仓平均（GT 只接受同压仓，平均是兜底口径），安培累加 → 双 LV 仓 32V×4A=128 EU/t → MV 档。</li>
 *   <li>能力向下取整：3 个 LV 仓 192 EU/t 仍不到 HV（512）。</li>
 * </ul>
 *
 * <p>这里只导出「能源仓能接受多少」的数据（供 P1 探针把能源仓格作为 {@link PowerDemand} sink 传给
 * {@link PowerPlanner}）；不代表实际配方负载。尚未接线到 {@code WorldStation} / 探针。</p>
 */
public final class MultiblockEnergy {
    private MultiblockEnergy() {}

    /** 去重后的有效输入仓（按坐标去重、保持首次出现顺序），不含动力仓。 */
    public static List<EnergyPort> inputs(List<EnergyPort> ports) {
        if (ports == null || ports.isEmpty()) return Collections.emptyList();
        Map<BlockPos3, EnergyPort> unique = new LinkedHashMap<>();
        for (EnergyPort p : ports) {
            if (p != null && p.isInput() && !unique.containsKey(p.pos)) unique.put(p.pos, p);
        }
        return new ArrayList<>(unique.values());
    }

    /** 整机实际可用 working amps：单仓 1A；多仓累加各仓 maxWorkingAmperesIn。 */
    public static int effectiveAmps(List<EnergyPort> ports) {
        List<EnergyPort> in = inputs(ports);
        if (in.isEmpty()) return 0;
        if (in.size() == 1) return 1;
        long sum = 0;
        for (EnergyPort p : in) sum += p.amps;
        return sum > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sum;
    }

    public static int averageVoltage(List<EnergyPort> ports) {
        List<EnergyPort> in = inputs(ports);
        if (in.isEmpty()) return 0;
        long sum = 0;
        for (EnergyPort p : in) sum += p.voltage;
        return (int) (sum / in.size());
    }

    /** 能源仓可接受的总 EU/t = 平均电压 × 有效安培（向下取整到 long）。 */
    public static long ratedEuT(List<EnergyPort> ports) {
        return (long) averageVoltage(ports) * (long) effectiveAmps(ports);
    }

    /**
     * 与 {@code MultiblockPower.processingTier()} 同口径：没有有效能源仓 → 1；否则
     * tier 从 0 起按 {@code power >= 32 << (2*tier)} 逐档上升（最多 8）。LV=1、MV=2、HV=3 …
     */
    public static int processingTier(List<EnergyPort> ports) {
        if (inputs(ports).isEmpty()) return 1;
        long power = ratedEuT(ports);
        int tier = 0;
        while (tier < 8 && power >= (32L << (2 * tier))) tier++;
        return tier;
    }

    /**
     * 把每个能源仓格导出为一条 {@link PowerDemand}（sink = 仓格；单仓 A=1，多仓 A=该仓标称 A；
     * EU/t = 电压×A，估算标记 estimated=true）。调用方把这些需求交给 {@link PowerPlanner} 去选源/布线。
     */
    public static List<PowerDemand> demands(List<EnergyPort> ports, String label) {
        List<EnergyPort> in = inputs(ports);
        if (in.isEmpty()) return Collections.emptyList();
        List<PowerDemand> out = new ArrayList<>(in.size());
        for (EnergyPort p : in) {
            int amps = in.size() == 1 ? 1 : p.amps;
            long eu = (long) p.voltage * (long) amps;
            int tier = PowerMath.tierOfVoltage(p.voltage);
            out.add(new PowerDemand(p.pos, label, tier, p.voltage, amps, eu, true,
                    "multiblock-hatch:" + label, p.acceptMask));
        }
        return out;
    }
}
