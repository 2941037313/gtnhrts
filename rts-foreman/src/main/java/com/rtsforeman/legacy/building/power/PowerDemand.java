package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.Objects;

/**
 * 一个用电 sink 的供电需求（不可变值对象）。
 *
 * <p>{@code sinkPos} 是单方块机器格或多方块能源仓格（不是控制器）。{@code voltage} 为期望的包电压，
 * 0 表示由 {@code tier} 推导（{@link PowerMath#voltage(int)}）；{@code amps} 为至少需要的安培数；
 * {@code euPerTick} 为峰值耗电（已含超频）。</p>
 */
public final class PowerDemand {
    public final BlockPos3 sinkPos;
    public final String label;
    /** 1=LV, 2=MV …（{@code WorldStation.tier} 口径；0=ULV）。 */
    public final int tier;
    /** 期望/可承受的包电压；0 = 由 tier 推导。 */
    public final int voltage;
    /** 实际需要同时供给的安培数（至少 1）。 */
    public final int amps;
    /** 峰值耗电（EU/t，含超频）。 */
    public final long euPerTick;
    /** true = 用 tier×1A 上限占位，非配方实测。 */
    public final boolean estimated;
    /** "recipe:<id>" 或 "tier-fallback" 等。 */
    public final String demandSource;
    /** 该 sink 可接线的面 bitmask（默认 6 面全可）。 */
    public final int acceptSides;

    public PowerDemand(BlockPos3 sinkPos, String label, int tier, int voltage, int amps, long euPerTick,
                       boolean estimated, String demandSource) {
        this(sinkPos, label, tier, voltage, amps, euPerTick, estimated, demandSource, PowerDirs.ALL);
    }

    public PowerDemand(BlockPos3 sinkPos, String label, int tier, int voltage, int amps, long euPerTick,
                       boolean estimated, String demandSource, int acceptSides) {
        this.sinkPos = Objects.requireNonNull(sinkPos, "sinkPos");
        this.label = label == null ? "" : label;
        this.tier = Math.max(0, tier);
        this.voltage = Math.max(0, voltage);
        this.amps = Math.max(1, amps);
        this.euPerTick = Math.max(0L, euPerTick);
        this.estimated = estimated;
        this.demandSource = demandSource == null ? "" : demandSource;
        this.acceptSides = acceptSides & PowerDirs.ALL;
    }

    /** 显式给出全部字段（测试 / 探针使用）。 */
    public static PowerDemand of(BlockPos3 sinkPos, String label, int tier, int amps, long euPerTick,
                                 boolean estimated, String demandSource) {
        long v = PowerMath.voltage(tier);
        return new PowerDemand(sinkPos, label, tier, (int) Math.min(Integer.MAX_VALUE, v), amps,
                euPerTick, estimated, demandSource);
    }

    /** 按整档 1A 上限估算：{@code eu = voltage(tier)}, amps=1, estimated=true。 */
    public static PowerDemand fallback(BlockPos3 sinkPos, String label, int tier) {
        long v = PowerMath.voltage(tier);
        return new PowerDemand(sinkPos, label, tier, (int) Math.min(Integer.MAX_VALUE, v), 1, v, true, "tier-fallback");
    }

    /**
     * 有配方 EU/t：按机器档位超频（次数 = clamp(machineTier − max(1, recipeTier), 0, 4)），
     * 电压 = voltage(machineTier)，安培 = ceil(eu / voltage) 至少 1。
     */
    public static PowerDemand fromRecipe(BlockPos3 sinkPos, String label, int machineTier, int recipeTier,
                                         long recipeEut, String recipeId) {
        long eu = PowerMath.overclockEut(recipeEut, recipeTier, machineTier);
        long v = PowerMath.voltage(machineTier);
        int a = PowerMath.ampsFor(eu, v);
        return new PowerDemand(sinkPos, label, machineTier, (int) Math.min(Integer.MAX_VALUE, v), a, eu,
                false, "recipe:" + (recipeId == null ? "" : recipeId));
    }

    /** 已知峰值 EU/t（非估算）：按档位电压折算安培。 */
    public static PowerDemand ofEut(BlockPos3 sinkPos, String label, int tier, long euPerTick, String demandSource) {
        long v = PowerMath.voltage(tier);
        int a = PowerMath.ampsFor(euPerTick, v);
        return new PowerDemand(sinkPos, label, tier, (int) Math.min(Integer.MAX_VALUE, v), a, euPerTick,
                false, demandSource);
    }

    /** 期望电压：显式 voltage>0 则用它，否则由 tier 推导。 */
    public int effectiveVoltage() {
        if (voltage > 0) return voltage;
        long v = PowerMath.voltage(tier);
        return v > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) v;
    }

    /** 归一化后的安培：max(amps, ceil(euPerTick / effectiveVoltage))，至少 1。 */
    public int requiredAmps() {
        return Math.max(1, Math.max(amps, PowerMath.ampsFor(euPerTick, effectiveVoltage())));
    }

    /** 是否是 S4 会规划的用电 sink（有位置、有正电压、有耗电或安培需求）。 */
    public boolean isElectric() {
        return effectiveVoltage() > 0 && (euPerTick > 0 || amps > 0);
    }

    public PowerDemand withAcceptSides(int mask) {
        return new PowerDemand(sinkPos, label, tier, voltage, amps, euPerTick, estimated, demandSource, mask);
    }

    public PowerDemand withAmps(int newAmps) {
        return new PowerDemand(sinkPos, label, tier, voltage, newAmps, euPerTick, estimated, demandSource, acceptSides);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PowerDemand)) return false;
        PowerDemand that = (PowerDemand) o;
        return tier == that.tier && voltage == that.voltage && amps == that.amps
                && euPerTick == that.euPerTick && estimated == that.estimated
                && acceptSides == that.acceptSides && sinkPos.equals(that.sinkPos)
                && label.equals(that.label) && demandSource.equals(that.demandSource);
    }

    @Override
    public int hashCode() {
        return Objects.hash(sinkPos, label, tier, voltage, amps, euPerTick, estimated, demandSource, acceptSides);
    }

    @Override
    public String toString() {
        return "PowerDemand{" + label + "@" + sinkPos + " T" + tier + " " + effectiveVoltage() + "V/"
                + amps + "A " + euPerTick + "EU/t" + (estimated ? " est" : "") + "}";
    }
}
