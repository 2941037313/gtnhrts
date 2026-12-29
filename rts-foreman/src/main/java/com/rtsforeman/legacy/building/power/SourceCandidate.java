package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.Objects;

/**
 * 一个候选电源（发电机 / 涡轮 / 电池缓冲 / 变压器）的快照（不可变）。由 GtPowerProbe 逐台产出；
 * 规划器只读。{@code outputMask} 是候选输出面 bitmask（0 视为 6 面全可）。
 */
public final class SourceCandidate {
    public enum Kind {
        GENERATOR,
        TURBINE,
        BATTERY_BUFFER,
        TRANSFORMER
    }

    public final BlockPos3 pos;
    public final Kind kind;
    /** PDU 输出电压（包电压）。 */
    public final int voltage;
    /** 输出安培数。 */
    public final int amps;
    /** 电池缓冲当前存量；发电机=内部缓存（只作参考）。 */
    public final long storedEu;
    /** 额定 EU/t = voltage*amps（不代表正在烧燃料）。 */
    public final long ratedEuT;
    /** 是否正在运行（gte.isActive() 之类）；未知=false。 */
    public final boolean producing;
    /** 候选输出面 bitmask；6 面全可用 {@link PowerDirs#ALL}。 */
    public final int outputMask;
    /** 已知正在烧/有燃料；电池=storedEu>0。 */
    public final boolean sustained;

    public SourceCandidate(BlockPos3 pos, Kind kind, int voltage, int amps, long storedEu, long ratedEuT,
                           boolean producing, int outputMask, boolean sustained) {
        this.pos = Objects.requireNonNull(pos, "pos");
        this.kind = kind == null ? Kind.GENERATOR : kind;
        this.voltage = Math.max(0, voltage);
        this.amps = Math.max(0, amps);
        this.storedEu = Math.max(0L, storedEu);
        this.ratedEuT = ratedEuT > 0 ? ratedEuT : PowerMath.ratedEuT(this.voltage, this.amps);
        this.producing = producing;
        this.outputMask = (outputMask & PowerDirs.ALL) == 0 ? PowerDirs.ALL : (outputMask & PowerDirs.ALL);
        this.sustained = sustained;
    }

    /** 便捷工厂：默认 producing/sustained=true、6 面全可、rated = V×A。测试里最常用。 */
    public static SourceCandidate of(BlockPos3 pos, Kind kind, int voltage, int amps) {
        return new SourceCandidate(pos, kind, voltage, amps, 0L, PowerMath.ratedEuT(voltage, amps),
                true, PowerDirs.ALL, true);
    }

    public static SourceCandidate of(BlockPos3 pos, Kind kind, int voltage, int amps, long storedEu,
                                     boolean producing, boolean sustained) {
        return new SourceCandidate(pos, kind, voltage, amps, storedEu, PowerMath.ratedEuT(voltage, amps),
                producing, PowerDirs.ALL, sustained);
    }

    /** 电池缓冲：只有 storedEu ≥ 1A×voltage 才能作为源。 */
    public static SourceCandidate battery(BlockPos3 pos, int voltage, int amps, long storedEu) {
        return new SourceCandidate(pos, Kind.BATTERY_BUFFER, voltage, amps, storedEu,
                PowerMath.ratedEuT(voltage, amps), false, PowerDirs.ALL, storedEu > 0);
    }

    /**
     * 是否可作为候选源：
     * 电池缓冲需 storedEu ≥ voltage（至少 1A 一 tick）；发电机/涡轮需 producing 或 storedEu>0；
     * 变压器需 producing 或 sustained。
     */
    public boolean available() {
        if (pos == null || voltage <= 0 || amps <= 0) return false;
        switch (kind) {
            case BATTERY_BUFFER:
                return storedEu >= voltage;
            case TRANSFORMER:
                return producing || sustained;
            default:
                return producing || storedEu > 0;
        }
    }

    /** 安全系数后的可用安培（不可用的源为 0）。 */
    public int usableAmps(double ampSafety) {
        return available() ? PowerMath.usableAmps(amps, ampSafety) : 0;
    }

    public boolean allowsSide(int dir) {
        return PowerDirs.allows(outputMask, dir);
    }

    /** 选源排序时的偏好：发电机/涡轮优先，其次电池，最后变压器。 */
    public int kindPriority() {
        switch (kind) {
            case GENERATOR:
                return 0;
            case TURBINE:
                return 1;
            case BATTERY_BUFFER:
                return 2;
            default:
                return 3;
        }
    }

    public SourceCandidate withOutputMask(int mask) {
        return new SourceCandidate(pos, kind, voltage, amps, storedEu, ratedEuT, producing, mask, sustained);
    }

    public SourceCandidate withStoredEu(long newStoredEu) {
        return new SourceCandidate(pos, kind, voltage, amps, newStoredEu, ratedEuT, producing, outputMask, sustained);
    }

    public SourceCandidate withProducing(boolean newProducing) {
        return new SourceCandidate(pos, kind, voltage, amps, storedEu, ratedEuT, newProducing, outputMask, sustained);
    }

    @Override
    public String toString() {
        return "SourceCandidate{" + kind + "@" + pos + " " + voltage + "V/" + amps + "A"
                + " stored=" + storedEu + " active=" + producing + "}";
    }
}
