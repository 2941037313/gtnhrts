package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.Objects;

/**
 * S4 蒸汽：一个用汽 sink 的稳态蒸汽需求（L/t），与 {@link PowerDemand}（EU/t）并列的第二种介质。
 *
 * <p>{@code sinkPos} 是单方块蒸汽机器格，或蒸汽多方块的受汽仓/控制器格；{@code acceptSides} 是
 * 该格可接蒸汽管的面 bitmask（{@link PowerDirs} 位，方向 = 从 sink 指向相邻管道格）。蒸汽没有压降/
 * 线损概念，只有「L/t 吞吐量」与「温度/气密性」约束，因此不携带 voltage/amps。</p>
 *
 * <p>需求来源优先级：<br>
 * 1) 配方显式固定蒸汽输入：Σ(蒸汽流体输入 mB) × batches ÷ durationTicks（向上取整），{@code estimated=false}，
 * {@code demandSource="recipe:<id>"}；<br>
 * 2) 没有显式蒸汽输入时回退 {@code GtMachineInspector.estimateSteamDemandLt} 的同口径公式（青铜 ×2、
 * 高压 ×4、蒸汽多方块 ×8，按机器类别 clamp），{@code estimated=true}，{@code demandSource="steam-fallback"}。</p>
 *
 * <p>纯 Java、不可变，无 Minecraft 依赖。</p>
 */
public final class SteamDemand {
    public final BlockPos3 sinkPos;
    public final String label;
    /** 稳态蒸汽需求（L/t = mB/t），≥0；0 的需求不会进入规划。 */
    public final long litersPerTick;
    /** true = 回退估算，不是配方实测固定输入。 */
    public final boolean estimated;
    /** "recipe:<id>" 或 "steam-fallback"。 */
    public final String demandSource;
    /** 可接蒸汽管的面 bitmask（默认 6 面全可）。 */
    public final int acceptSides;

    public SteamDemand(BlockPos3 sinkPos, String label, long litersPerTick, boolean estimated,
                       String demandSource, int acceptSides) {
        this.sinkPos = Objects.requireNonNull(sinkPos, "sinkPos");
        this.label = label == null ? "" : label;
        this.litersPerTick = Math.max(0L, litersPerTick);
        this.estimated = estimated;
        this.demandSource = demandSource == null ? "" : demandSource;
        this.acceptSides = acceptSides & PowerDirs.ALL;
    }

    public static SteamDemand of(BlockPos3 sinkPos, String label, long litersPerTick, boolean estimated,
                                 String demandSource) {
        return new SteamDemand(sinkPos, label, litersPerTick, estimated, demandSource, PowerDirs.ALL);
    }

    public static SteamDemand of(BlockPos3 sinkPos, String label, long litersPerTick, boolean estimated,
                                 String demandSource, int acceptSides) {
        return new SteamDemand(sinkPos, label, litersPerTick, estimated, demandSource, acceptSides);
    }

    /** 配方固定蒸汽输入算出的需求（非估算）。 */
    public static SteamDemand fromFixedRecipe(BlockPos3 sinkPos, String label, long litersPerTick, String recipeId) {
        return new SteamDemand(sinkPos, label, litersPerTick, false,
                "recipe:" + (recipeId == null ? "" : recipeId), PowerDirs.ALL);
    }

    /** 按机器类别/配方 EU/t 回退估算的需求（estimated=true）。 */
    public static SteamDemand fallback(BlockPos3 sinkPos, String label, long litersPerTick) {
        return new SteamDemand(sinkPos, label, litersPerTick, true, "steam-fallback", PowerDirs.ALL);
    }

    public boolean isSteam() {
        return litersPerTick > 0L;
    }

    public SteamDemand withAcceptSides(int mask) {
        return new SteamDemand(sinkPos, label, litersPerTick, estimated, demandSource, mask);
    }

    public SteamDemand withSinkPos(BlockPos3 newSinkPos, int mask) {
        return new SteamDemand(newSinkPos, label, litersPerTick, estimated, demandSource, mask);
    }

    public SteamDemand withLitersPerTick(long newLitersPerTick) {
        return new SteamDemand(sinkPos, label, newLitersPerTick, estimated, demandSource, acceptSides);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof SteamDemand)) return false;
        SteamDemand that = (SteamDemand) o;
        return litersPerTick == that.litersPerTick && estimated == that.estimated
                && acceptSides == that.acceptSides && sinkPos.equals(that.sinkPos)
                && label.equals(that.label) && demandSource.equals(that.demandSource);
    }

    @Override
    public int hashCode() {
        return Objects.hash(sinkPos, label, litersPerTick, estimated, demandSource, acceptSides);
    }

    @Override
    public String toString() {
        return "SteamDemand{" + label + "@" + sinkPos + " " + litersPerTick + "L/t" + (estimated ? " est" : "") + "}";
    }
}
