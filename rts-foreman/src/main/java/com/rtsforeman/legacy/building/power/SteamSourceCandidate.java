package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.Objects;

/**
 * S4 蒸汽：一个候选蒸汽源（锅炉 / 蒸汽罐）的快照（不可变）。由 {@code GtSteamProbe} 逐台产出；规划器只读。
 *
 * <ul>
 *   <li>{@link Kind#BOILER}：额定产汽 {@code ratedLt}（L/t，按 GT 锅炉类名/元数据或 Railcraft 火箱口径）；
 *       只要 ratedLt &gt; 0 就可用（冷锅炉可以加燃料；active 只作「是否正在烧」的提示）。</li>
 *   <li>{@link Kind#STEAM_TANK}：缓冲源，{@code storedLt} 是罐内现有蒸汽量，{@code ratedLt} 取
 *       min(storedLt, {@link SteamMath#TANK_OUTPUT_LT})（沿用 inspectPowerBudget 的 64 L/t 约定）；
 *       只有 storedLt &gt; 0 才可用。它只是缓冲，不是持续供给。</li>
 * </ul>
 *
 * <p>{@code outputMask} 是候选输出面 bitmask（0 视为 6 面全可）；{@link #PSEUDO_VOLTAGE} 等换算只在
 * {@link SteamPlanner} 适配进 {@link PowerPlanner} 时发生。</p>
 */
public final class SteamSourceCandidate {
    public enum Kind {
        BOILER,
        STEAM_TANK
    }

    public final BlockPos3 pos;
    public final Kind kind;
    /** 额定/可分配蒸汽 L/t。 */
    public final long ratedLt;
    /** 当前罐内/锅炉缓冲的蒸汽量（L）；未知为 0。 */
    public final long storedLt;
    /** 是否正在产汽/运行（gte.isActive 等）；未知=false，仅作提示。 */
    public final boolean active;
    /** 候选输出面 bitmask；6 面全可用为 {@link PowerDirs#ALL}。 */
    public final int outputMask;
    /** 已知可持续产汽/有燃料；锅炉=active，蒸汽罐=storedLt&gt;0。 */
    public final boolean sustained;

    public SteamSourceCandidate(BlockPos3 pos, Kind kind, long ratedLt, long storedLt, boolean active,
                                int outputMask, boolean sustained) {
        this.pos = Objects.requireNonNull(pos, "pos");
        this.kind = kind == null ? Kind.BOILER : kind;
        this.ratedLt = Math.max(0L, ratedLt);
        this.storedLt = Math.max(0L, storedLt);
        this.active = active;
        this.outputMask = (outputMask & PowerDirs.ALL) == 0 ? PowerDirs.ALL : (outputMask & PowerDirs.ALL);
        this.sustained = sustained;
    }

    /** 锅炉候选（默认 6 面全可输出）。 */
    public static SteamSourceCandidate boiler(BlockPos3 pos, long ratedLt, long storedLt, boolean active) {
        return new SteamSourceCandidate(pos, Kind.BOILER, ratedLt, storedLt, active, PowerDirs.ALL, active);
    }

    public static SteamSourceCandidate boiler(BlockPos3 pos, long ratedLt, long storedLt, boolean active,
                                              int outputMask) {
        return new SteamSourceCandidate(pos, Kind.BOILER, ratedLt, storedLt, active, outputMask, active);
    }

    /** 蒸汽罐/缓冲候选：rated = min(stored, TANK_OUTPUT_LT)。 */
    public static SteamSourceCandidate tank(BlockPos3 pos, long storedLt, int outputMask) {
        long stored = Math.max(0L, storedLt);
        return new SteamSourceCandidate(pos, Kind.STEAM_TANK, Math.min(stored, SteamMath.TANK_OUTPUT_LT),
                stored, false, outputMask, stored > 0L);
    }

    /** 显式全字段工厂（测试 / 探针 / 外部调制）。 */
    public static SteamSourceCandidate of(BlockPos3 pos, Kind kind, long ratedLt, long storedLt, boolean active,
                                          int outputMask, boolean sustained) {
        return new SteamSourceCandidate(pos, kind, ratedLt, storedLt, active, outputMask, sustained);
    }

    /** 是否可作为候选源：锅炉需 ratedLt&gt;0；蒸汽罐需 storedLt&gt;0 且 ratedLt&gt;0。 */
    public boolean available() {
        if (pos == null || ratedLt <= 0L) return false;
        return kind == Kind.BOILER || storedLt > 0L;
    }

    /** 安全系数后的可分配 L/t（不可用返回 0）。 */
    public long usableLt(double capacitySafety) {
        return available() ? SteamMath.usableLt(ratedLt, capacitySafety) : 0L;
    }

    public boolean allowsSide(int dir) {
        return PowerDirs.allows(outputMask, dir);
    }

    /** 选源排序偏好：锅炉优先，其次缓冲罐。 */
    public int kindPriority() {
        return kind == Kind.BOILER ? 0 : 1;
    }

    public SteamSourceCandidate withOutputMask(int mask) {
        return new SteamSourceCandidate(pos, kind, ratedLt, storedLt, active, mask, sustained);
    }

    public SteamSourceCandidate withRatedLt(long newRatedLt) {
        return new SteamSourceCandidate(pos, kind, newRatedLt, storedLt, active, outputMask, sustained);
    }

    public SteamSourceCandidate withStoredLt(long newStoredLt) {
        return new SteamSourceCandidate(pos, kind, ratedLt, newStoredLt, active, outputMask, sustained);
    }

    @Override
    public String toString() {
        return "SteamSourceCandidate{" + kind + "@" + pos + " rated=" + ratedLt + "L/t stored=" + storedLt
                + "L active=" + active + "}";
    }
}
