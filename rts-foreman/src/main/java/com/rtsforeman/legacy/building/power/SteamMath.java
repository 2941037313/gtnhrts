package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.production.recipe.IngredientSpec;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.RecipeStep;
import com.rtsforeman.legacy.world.StationType;
import com.rtsforeman.legacy.world.WorldStation;

import java.util.Locale;

/**
 * S4 蒸汽规划的纯数学/纯规则工具（与供电的 {@link PowerMath} 并列，无 MC/GT 类）。
 *
 * <p>口径要点：<br>
 * - 蒸汽流体：{@code ItemKey.fluid("steam")}（大小写不敏感）。固定输入按 {@code RecipeStep.inputs} 中
 * 未被跳过/不消耗的 steam 流体项求和；{@code L/t = ceil(ΣmB × batches ÷ durationTicks)}。<br>
 * - 回退估算与 {@code GtMachineInspector.estimateSteamDemandLt} 完全同公式（青铜 ×2、高压 ×4、
 * 蒸汽多方块 ×8，分别 clamp 到 [8,32] / [16,64] / [32,128]；无 EU/t 时按机器类别常数），
 * 这里内联复制是为了无头 JUnit 不加载 GT/FML 类。<br>
 * - 锅炉额定产汽与 {@code GtMachineInspector.ratedBoilerSteamLt} 同表（类名 + metaTileId），
 * 纯函数便于单测与探针共用。<br>
 * - 管道：GT {@code MTEFluidPipe.mCapacity} 就是该管道的 L/t 稳态吞吐（getCapacity()=mCapacity×20×mPipeAmount
 * L/s，单通道每 tick = mCapacity）；只有单通道、气密、耐热 ≥ 蒸汽温度（默认 400 K）的管道可用于蒸汽。<br>
 * - {@link #PSEUDO_VOLTAGE} 只用于把蒸汽问题适配进 {@link PowerPlanner} 的「电压/电流」槽位：
 * 管道与蒸汽源都用同一个伪电压，线损 0，安培 = L/t。不是真实的 EU 电压，不可展示给玩家。</p>
 */
public final class SteamMath {
    /** GTNH（2.9.x）蒸汽流体温度：400 K；木管（耐热 350 K、非气密）不能走蒸汽。 */
    public static final int DEFAULT_STEAM_TEMPERATURE = 400;
    /**
     * 适配 {@link PowerPlanner} 用的伪电压（只用于内部换算）：要求管道/源都用它，
     * 远高于任何 L/t 需求，使 {@code ampsFor(litres, V)} 恒为 1、不会触发电气上的变压器/损耗分支。
     */
    public static final int PSEUDO_VOLTAGE = 1_000_000;
    /** 与 {@code inspectPowerBudget} 对含蒸汽流体储罐的约定一致：每个储罐按 64 L/t 候选能力。 */
    public static final int TANK_OUTPUT_LT = 64;
    /** 与 {@code inspectPowerBudget} 对 Railcraft 锅炉火箱的约定一致：180 L/t。 */
    public static final int RAILCRAFT_FIREBOX_LT = 180;

    private SteamMath() {}

    /** 该 ItemKey 是否是蒸汽流体（"steam"，大小写不敏感）。 */
    public static boolean isSteamFluid(ItemKey key) {
        if (key == null || !key.isFluid()) return false;
        String n = key.getFluidName();
        return n != null && n.equalsIgnoreCase("steam");
    }

    /**
     * 配方每 batch 的固定蒸汽输入量（mB，= L）；没有蒸汽输入返回 0。
     * 跳过非消耗项、编程电路、count≤0，以及首个可选值不是 steam 的输入项。
     */
    public static long fixedSteamInputMb(RecipeStep recipe) {
        if (recipe == null) return 0L;
        long sum = 0L;
        for (IngredientSpec in : recipe.inputs) {
            if (in == null || in.nonConsumed || in.isProgrammedCircuit || in.count <= 0) continue;
            if (in.alternatives == null || in.alternatives.isEmpty()) continue;
            if (!isSteamFluid(in.alternatives.get(0))) continue;
            sum = saturatingAdd(sum, in.count);
        }
        return sum;
    }

    /**
     * 固定蒸汽输入的稳态需求（L/t）：
     * {@code ceil(ΣmB × batches ÷ durationTicks)}。没有蒸汽输入（或需求为 0）返回 -1。
     */
    public static long fixedSteamInputLitersPerTick(RecipeStep recipe, int batches) {
        if (recipe == null) return -1L;
        long perBatch = fixedSteamInputMb(recipe);
        if (perBatch <= 0L) return -1L;
        long b = Math.max(1, batches);
        long total = saturatingMul(perBatch, b);
        long ticks = Math.max(1, recipe.durationTicks);
        return ceilDiv(total, ticks);
    }

    /** 向上取整的 a/b（a≤0 返回 0；b≤0 返回 a），饱和到 {@link Long#MAX_VALUE}。 */
    public static long ceilDiv(long a, long b) {
        if (a <= 0L) return 0L;
        if (b <= 0L) return a;
        long q = a / b;
        if (a % b != 0L && q < Long.MAX_VALUE) q++;
        return q;
    }

    /**
     * 与 {@code GtMachineInspector.estimateSteamDemandLt(st, recipeEuPerTick)} 同公式的纯 Java 副本：
     * 青铜 ×2 → clamp [8,32]；高压 ×4 → clamp [16,64]；蒸汽多方块 ×8 → clamp [32,128]；
     * 无 EU/t 时按机器类别给默认值（青铜炉 8 / 青铜其它 16、合金炉/锻造锤 32；高压同类别 32/64；
     * 蒸汽多方块 64）。非蒸汽站返回 0。
     */
    public static long fallbackSteamDemandLt(WorldStation st, long recipeEuPerTick) {
        if (st == null) return 0L;
        boolean positive = recipeEuPerTick > 0L;
        if (st.type == StationType.GT_MULTIBLOCK && isSteamMultiblock(st)) {
            long base = positive ? saturatingMul(recipeEuPerTick, 8L) : 64L;
            return clamp(base, 32L, 128L);
        }
        String id = st.machineId == null ? "" : st.machineId;
        boolean heavy = id.contains("alloy") || id.contains("hammer");
        if (st.isHighPressureSteam()) {
            if (positive) return clamp(saturatingMul(recipeEuPerTick, 4L), 16L, 64L);
            return heavy ? 64L : 32L;
        }
        if (st.isBronzeSteam()) {
            if (positive) return clamp(saturatingMul(recipeEuPerTick, 2L), 8L, 32L);
            if (id.contains("furnace")) return 8L;
            return heavy ? 32L : 16L;
        }
        return 0L;
    }

    /** 与 {@code PowerDemandEstimator.isSteamMultiblock} / {@code GtMachineInspector.isSteamMultiblockStation} 同口径。 */
    public static boolean isSteamMultiblock(WorldStation st) {
        if (st == null || st.type != StationType.GT_MULTIBLOCK) return false;
        if (st.metaTileId >= 31041 && st.metaTileId <= 31100) return true;
        String n = st.displayName != null ? st.displayName.toLowerCase(Locale.ROOT) : "";
        return n.contains("steam ") || n.contains("蒸汽");
    }

    /** 蒸汽 sink：青铜/高压蒸汽单方块，或蒸汽多方块。 */
    public static boolean isSteamStation(WorldStation st) {
        if (st == null) return false;
        if (st.isBronzeSteam() || st.isHighPressureSteam()) return true;
        return isSteamMultiblock(st);
    }

    /**
     * 锅炉额定产汽（L/t）。与 {@code GtMachineInspector.ratedBoilerSteamLt(cls, metaTileId)} 逐行同表。
     */
    public static int ratedBoilerSteamLt(String simpleClassName, int metaTileId) {
        String cls = simpleClassName == null ? "" : simpleClassName;
        if (cls.contains("LargeBoilerTungstenSteel")) return 4000;
        if (cls.contains("LargeBoilerTitanium")) return 2000;
        if (cls.contains("LargeBoilerSteel")) return 1200;
        if (cls.contains("LargeBoilerBronze")) return 800;
        if (cls.contains("SolarSteel") || metaTileId == 114) return 18;
        if (cls.contains("Lava") || metaTileId == 102) return 30;
        if (cls.contains("Steel") || metaTileId == 101) return 15;
        if (cls.contains("Solar") || metaTileId == 105) return 6;
        return 6; // 小型燃煤锅炉（120 L/s = 6 L/t）
    }

    /** GT 锅炉类名（与 inspectPowerBudget 分支同口径）；Railcraft 火箱由探针单独按类名识别。 */
    public static boolean isGtBoilerClass(String simpleClassName) {
        if (simpleClassName == null) return false;
        return simpleClassName.startsWith("MTEBoiler") || simpleClassName.startsWith("MTELargeBoiler")
                || simpleClassName.startsWith("MTEThermalBoiler") || simpleClassName.startsWith("MTEAdvancedBoiler");
    }

    /** 管道每 tick 吞吐 = mCapacity × mPipeAmount（单通道就是 mCapacity；多通道每通道 mCapacity）。 */
    public static int pipeThroughputLt(int capacityField, int pipeAmount) {
        long a = Math.max(0L, capacityField);
        long b = Math.max(0, pipeAmount);
        long v = a * b;
        return v > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) v;
    }

    /** 与 {@link PowerMath#usableAmps(int, double)} 同口径的 long 版（最小 1，除非 rated≤0 或 safety≤0）。 */
    public static long usableLt(long ratedLt, double capacitySafety) {
        if (ratedLt <= 0L) return 0L;
        if (capacitySafety <= 0.0) return 0L;
        if (capacitySafety >= 1.0) return ratedLt;
        double scaled = Math.floor(ratedLt * capacitySafety + 1e-9);
        long s = scaled >= (double) Long.MAX_VALUE ? Long.MAX_VALUE : (long) scaled;
        if (s < 1L) s = 1L;
        return Math.min(ratedLt, s);
    }

    public static long clamp(long v, long min, long max) {
        return v < min ? min : (v > max ? max : v);
    }

    public static long saturatingAdd(long a, long b) {
        if (b > 0L && a > Long.MAX_VALUE - b) return Long.MAX_VALUE;
        if (b < 0L && a < Long.MIN_VALUE - b) return Long.MIN_VALUE;
        return a + b;
    }

    public static long saturatingMul(long a, long b) {
        if (a == 0L || b == 0L) return 0L;
        boolean neg = (a < 0L) ^ (b < 0L);
        long aa = a == Long.MIN_VALUE ? Long.MAX_VALUE : Math.abs(a);
        long bb = b == Long.MIN_VALUE ? Long.MAX_VALUE : Math.abs(b);
        if (aa > Long.MAX_VALUE / bb) return neg ? Long.MIN_VALUE : Long.MAX_VALUE;
        long r = aa * bb;
        return neg ? -r : r;
    }
}
