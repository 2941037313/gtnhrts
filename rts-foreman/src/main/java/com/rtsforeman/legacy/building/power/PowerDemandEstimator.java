package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.production.recipe.RecipeStep;
import com.rtsforeman.legacy.world.StationType;
import com.rtsforeman.legacy.world.WorldStation;

import java.util.Collections;
import java.util.List;

/**
 * S4 P1（可选）：把 {@code WorldStation} + {@code RecipeStep} 转成 {@link PowerDemand}。
 *
 * <p>优先级与设计 4.1 相同：<br>
 * 1) 电力单方块 + {@code recipe.eut > 0}：按机器档位超频（与 {@code WorldStation.estimateDurationTicksOn}
 * 同口径：clamp(tier − max(1, recipe.minTier), 0, 4)），EU/t = eut × 4^oc，A = ceil(EU/t ÷ tier 电压)；
 * 2) 电力单方块 + 配方 EU/t 未知（{@code recipe == null} / {@code eut <= 0}）：回退旧的「整档 1A 上限」；
 * 3) 多方块：sink 是各能源仓格，复用 {@link MultiblockEnergy#demands}（单仓 1A / 多仓累加，与
 * {@code MultiblockPower.processingTier} 同口径）；没有能源仓数据时回退整机 tier 的 1A 上限；
 * 4) 蒸汽（{@code gt:steam_bronze}/{@code gt:steam_hp}/蒸汽多方块）不是电 sink：{@link #estimate}
 * 仍返回空列表（EU 需求）；它们由并列的 {@link #estimateSteam(WorldStation, RecipeStep, String)}
 * 产出 {@link SteamDemand}（L/t，固定蒸汽输入优先、否则按 {@link SteamMath#fallbackSteamDemandLt} 回退）。</p>
 *
 * <p>纯 Java、无 Minecraft 依赖。不修改任何现有 {@code estimateElectricDemandEuT} 语义。</p>
 */
public final class PowerDemandEstimator {
    private PowerDemandEstimator() {}

    public static List<PowerDemand> estimate(WorldStation st, RecipeStep recipe) {
        return estimate(st, recipe, st == null ? null : st.displayName);
    }

    public static List<PowerDemand> estimate(WorldStation st, RecipeStep recipe, String label) {
        if (st == null) return Collections.emptyList();
        if (!isElectricStation(st)) return Collections.emptyList();
        String name = label == null || label.isEmpty()
                ? (st.displayName == null || st.displayName.isEmpty() ? st.machineId : st.displayName) : label;
        if (st.type == StationType.GT_MULTIBLOCK) {
            if (!st.energyPorts.isEmpty()) return MultiblockEnergy.demands(st.energyPorts, name);
            if (st.tier < 1) return Collections.emptyList();
            return Collections.singletonList(PowerDemand.fallback(st.pos, name, st.tier));
        }
        if (st.tier < 1) return Collections.emptyList();
        if (recipe != null && recipe.eut > 0) {
            return Collections.singletonList(PowerDemand.fromRecipe(st.pos, name, st.tier, recipe.minTier,
                    recipe.eut, recipe.recipeId));
        }
        return Collections.singletonList(PowerDemand.fallback(st.pos, name, st.tier));
    }

    /** 所有 demands 的 EU/t 之和（空列表 = 0）。 */
    public static long estimateEuT(WorldStation st, RecipeStep recipe) {
        long sum = 0L;
        for (PowerDemand d : estimate(st, recipe)) {
            if (d == null) continue;
            if (d.euPerTick > Long.MAX_VALUE - sum) return Long.MAX_VALUE;
            sum += d.euPerTick;
        }
        return sum;
    }

    /** 该站点是否是 S4 会规划的电工站（蒸汽/原版/存储等返回 false）。 */
    public static boolean isElectricStation(WorldStation st) {
        if (st == null) return false;
        if (st.isBronzeSteam() || st.isHighPressureSteam()) return false;
        if (st.type != StationType.GT_SINGLEBLOCK && st.type != StationType.GT_MULTIBLOCK) return false;
        return !isSteamMultiblock(st);
    }

    /**
     * 与 {@code GtMachineInspector.isSteamMultiblockStation} 同口径（蒸汽多方块 metaTileId 31041..31100，
     * 或显示名含 "steam "/"蒸汽"）。这里内联复制是为了不在无头 JUnit 环境加载会触碰 FML Loader 的检查器类。
     */
    static boolean isSteamMultiblock(WorldStation st) {
        return SteamMath.isSteamMultiblock(st);
    }

    /** 该站点是否是蒸汽 sink（青铜/高压蒸汽单方块，或蒸汽多方块）。 */
    public static boolean isSteamStation(WorldStation st) {
        return SteamMath.isSteamStation(st);
    }

    /**
     * S4 蒸汽：把 {@code WorldStation} + {@code RecipeStep} 转成 {@link SteamDemand}（L/t）。非蒸汽站 → 空列表。
     *
     * <p>优先级：<br>
     * 1) 配方显式固定蒸汽输入：{@code ceil(Σ steam 流体 mB × 1 batch ÷ durationTicks)}，
     *    {@code estimated=false}，{@code demandSource="recipe:<id>"}；<br>
     * 2) 没有显式蒸汽输入：回退 {@code SteamMath.fallbackSteamDemandLt(st, recipe.eut)}
     *    （与 {@code GtMachineInspector.estimateSteamDemandLt} 同公式：青铜 ×2 / 高压 ×4 / 蒸汽多方块 ×8，
     *    分别 clamp 到 [8,32]/[16,64]/[32,128]），{@code estimated=true}，{@code demandSource="steam-fallback"}。</p>
     *
     * <p>sinkPos 取 {@code st.pos}（单方块机器格 / 蒸汽多方块控制器格），acceptSides 默认 6 面全可；
     * 探针/调用方可用 {@link SteamDemand#withSinkPos} + {@link GtSteamProbe#sinkAcceptMask} 收敛到
     * 真实的受汽面（蒸汽多方块目前没有可靠的受汽仓坐标，见设计文档「剩余工作」）。</p>
     */
    public static List<SteamDemand> estimateSteam(WorldStation st, RecipeStep recipe) {
        return estimateSteam(st, recipe, null);
    }

    public static List<SteamDemand> estimateSteam(WorldStation st, RecipeStep recipe, String label) {
        if (st == null || !SteamMath.isSteamStation(st)) return Collections.emptyList();
        String name = label == null || label.isEmpty()
                ? (st.displayName == null || st.displayName.isEmpty() ? st.machineId : st.displayName) : label;
        long fixed = SteamMath.fixedSteamInputLitersPerTick(recipe, 1);
        if (fixed > 0L) {
            return Collections.singletonList(SteamDemand.fromFixedRecipe(st.pos, name, fixed,
                    recipe == null ? null : recipe.recipeId));
        }
        long eut = recipe == null ? -1L : recipe.eut;
        long lpt = SteamMath.fallbackSteamDemandLt(st, eut > 0L ? eut : 0L);
        if (lpt <= 0L) return Collections.emptyList();
        return Collections.singletonList(SteamDemand.fallback(st.pos, name, lpt));
    }

    /** 所有蒸汽 demands 的 L/t 之和（空列表 = 0）。 */
    public static long estimateSteamLt(WorldStation st, RecipeStep recipe) {
        long sum = 0L;
        for (SteamDemand d : estimateSteam(st, recipe)) {
            if (d == null) continue;
            sum = SteamMath.saturatingAdd(sum, d.litersPerTick);
        }
        return sum;
    }
}
