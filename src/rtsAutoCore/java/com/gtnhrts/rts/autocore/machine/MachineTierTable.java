package com.gtnhrts.rts.autocore.machine;

/**
 * Frozen voltage tier names and EU/t thresholds. Tier 0 has no voltage requirement.
 * Voltage-to-tier conversion is deliberately not provided here; that belongs to P052.
 */
public final class MachineTierTable {

    public static final int MIN_TIER = 0;
    public static final int MAX_TIER = 9;
    private static final String[] NAMES = {
        "NONE", "LV", "MV", "HV", "EV", "IV", "LuV", "ZPM", "UV", "UHV"
    };
    private static final long[] EU_PER_TICK = {
        0L, 32L, 128L, 512L, 2_048L, 8_192L, 32_768L, 131_072L, 524_288L, 2_097_152L
    };

    private MachineTierTable() {
    }

    public static boolean isValid(int tier) {
        return tier >= MIN_TIER && tier <= MAX_TIER;
    }

    public static void requireValid(int tier) {
        if (!isValid(tier)) {
            throw new IllegalArgumentException("tier must be in [0, 9]");
        }
    }

    public static String name(int tier) {
        requireValid(tier);
        return NAMES[tier];
    }

    public static long euPerTick(int tier) {
        requireValid(tier);
        return EU_PER_TICK[tier];
    }
}
