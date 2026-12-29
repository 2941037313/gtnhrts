package com.rtsforeman.legacy.building.power;

/**
 * S4 供电规划的纯数学工具：电压档、超频 EU/t、安培折算、线损与可送达长度。
 *
 * <p>口径与既有 {@code RecipeStep.euToTier} / {@code WorldStation.estimateDurationTicksOn} 对齐：
 * tier 0=ULV(8V)、1=LV(32V)、2=MV(128V) …… 电压 {@code 8L << (2*tier)}；
 * 每超频一档 EU/t ×4，次数 = clamp(machineTier − max(1, recipeTier), 0, 4)。</p>
 *
 * <p>线损口径（保守，待实机校准）：一个安培的包走 {@code hops} 个线缆格损耗
 * {@code hops * lossPerMeter} 伏；{@code deliveredEuT = amps * max(0, sourceVoltage − hops*lossPerMeter)}。</p>
 */
public final class PowerMath {
    public static final int ULV = 0;
    public static final int LV = 1;
    public static final int MV = 2;
    public static final int HV = 3;
    public static final int EV = 4;
    public static final int IV = 5;
    public static final int LuV = 6;
    public static final int ZPM = 7;
    public static final int UV = 8;
    /** GT5U 以 ZPM 之上到 UXV(14) 为常见最高档；更高的 tier 仍接受但按 15 封顶。 */
    public static final int MAX_TIER = 15;
    public static final int DEFAULT_MAX_OVERCLOCKS = 4;

    private PowerMath() {}

    /** {@code 8L << (2*tier)}：tier 0→8, 1→32, 2→128, 3→512, 4→2048 …… 负数 tier 视为 0。 */
    public static long voltage(int tier) {
        if (tier <= 0) return 8L;
        int t = Math.min(tier, MAX_TIER);
        return 8L << (2 * t);
    }

    /** 能承受 {@code voltage} 伏的最低档位（{@code voltage(t) >= voltage}）；≤8 → 0。 */
    public static int tierOfVoltage(long voltage) {
        for (int t = 0; t <= MAX_TIER; t++) {
            if (voltage(t) >= voltage) return t;
        }
        return MAX_TIER;
    }

    /**
     * 与 {@code RecipeStep.euToTier} 完全一致的配方档位分桶（>131072 → 8）。
     * 注意它只用于配方/机器档位语义，供应电压换算请用 {@link #tierOfVoltage(long)}。
     */
    public static int euToTier(long euPerTick) {
        if (euPerTick <= 8) return 0;        // ULV
        if (euPerTick <= 32) return 1;       // LV
        if (euPerTick <= 128) return 2;      // MV
        if (euPerTick <= 512) return 3;      // HV
        if (euPerTick <= 2048) return 4;     // EV
        if (euPerTick <= 8192) return 5;     // IV
        if (euPerTick <= 32768) return 6;    // LuV
        if (euPerTick <= 131072) return 7;   // ZPM
        return 8;                            // UV+
    }

    /** 超频次数：clamp(machineTier − max(1, recipeTier), 0, 4)。 */
    public static int overclockCount(int recipeTier, int machineTier) {
        return overclockCount(recipeTier, machineTier, DEFAULT_MAX_OVERCLOCKS);
    }

    public static int overclockCount(int recipeTier, int machineTier, int maxOverclocks) {
        int oc = machineTier - Math.max(1, recipeTier);
        if (oc < 0) oc = 0;
        return Math.min(oc, Math.max(0, maxOverclocks));
    }

    /** 配方在机器档位超频后的峰值 EU/t；溢出时饱和到 {@link Long#MAX_VALUE}。 */
    public static long overclockEut(long recipeEut, int recipeTier, int machineTier) {
        return overclockEut(recipeEut, recipeTier, machineTier, DEFAULT_MAX_OVERCLOCKS);
    }

    public static long overclockEut(long recipeEut, int recipeTier, int machineTier, int maxOverclocks) {
        if (recipeEut <= 0) return 0L;
        int oc = overclockCount(recipeTier, machineTier, maxOverclocks);
        long out = recipeEut;
        for (int i = 0; i < oc; i++) {
            if (out > Long.MAX_VALUE / 4L) return Long.MAX_VALUE;
            out *= 4L;
        }
        return out;
    }

    /** 供给 {@code euPerTick} 至少需要的安培数 = ceil(EU/t ÷ 电压)，至少 1A。电压 ≤0 时保守返回 1。 */
    public static int ampsFor(long euPerTick, long voltage) {
        if (euPerTick <= 0 || voltage <= 0) return 1;
        long amps = (euPerTick + voltage - 1) / voltage;
        if (amps > Integer.MAX_VALUE) return Integer.MAX_VALUE;
        return (int) Math.max(1L, amps);
    }

    /** ceil(a / b)（向上取整），结果至少 1；b ≤ 0 时保守返回 1。 */
    public static int ceilDiv(long a, long b) {
        if (b <= 0) return 1;
        if (a <= 0) return 1;
        long q = (a + b - 1) / b;
        if (q > Integer.MAX_VALUE) return Integer.MAX_VALUE;
        return (int) Math.max(1L, q);
    }

    /**
     * 电源在安培安全系数下可用于本规划的可分配安培数。
     *
     * <p>保守口径：{@code max(1, floor(ratedAmps * ampSafety))}（ratedAmps ≥1 时），
     * 例如 4A×0.8 → 3A（对应设计 5.4「三台 1A 机器共用 4A 源」的例子）；
     * 1A 的发电机/电池缓冲不会被安全系数直接抹成 0，但 4A→3A 已经留出余量。
     * ampSafety ≤0 视为不可用（0A）；ampSafety ≥1 视为全额可用。</p>
     */
    public static int usableAmps(int ratedAmps, double ampSafety) {
        if (ratedAmps <= 0) return 0;
        if (ampSafety <= 0.0) return 0;
        if (ampSafety >= 1.0) return ratedAmps;
        long scaled = (long) Math.floor(ratedAmps * ampSafety + 1e-9);
        if (scaled < 1L) scaled = 1L;
        return (int) Math.min(ratedAmps, scaled);
    }

    /** 一个安培的包走 {@code hops} 个线缆格消耗的电压（≥0）。 */
    public static long lossVoltage(int hops, int lossPerMeter) {
        if (hops <= 0 || lossPerMeter <= 0) return 0L;
        return (long) hops * (long) lossPerMeter;
    }

    /** {@code amps * max(0, sourceVoltage − hops*lossPerMeter)}。 */
    public static long deliveredEuT(int amps, long sourceVoltage, int hops, int lossPerMeter) {
        long perAmp = sourceVoltage - lossVoltage(hops, lossPerMeter);
        if (perAmp <= 0) return 0L;
        long total = perAmp * (long) Math.max(0, amps);
        return total < 0 ? Long.MAX_VALUE : total;
    }

    /**
     * 在给定线损下，仍能送到 {@code euPerTick} 的最大线缆格数（hops）。
     * 返回 -1 表示 0 格也送不到（{@code amps*sourceVoltage < euPerTick}）；
     * 线损为 0 时返回 {@link Integer#MAX_VALUE}。
     */
    public static int maxHopsForLoss(long euPerTick, int amps, long sourceVoltage, int lossPerMeter) {
        long totalAtSource = sourceVoltage * (long) Math.max(1, amps);
        if (totalAtSource < euPerTick) return -1;
        if (lossPerMeter <= 0 || amps <= 0) return Integer.MAX_VALUE;
        long surplus = totalAtSource - Math.max(0L, euPerTick);
        long perHop = (long) lossPerMeter * (long) amps;
        long hops = surplus / perHop;
        return hops > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) hops;
    }

    /** 额定 EU/t = voltage × amps（饱和）。 */
    public static long ratedEuT(int voltage, int amps) {
        long v = Math.max(0, voltage);
        long a = Math.max(0, amps);
        if (v != 0 && a > Long.MAX_VALUE / v) return Long.MAX_VALUE;
        return v * a;
    }
}
