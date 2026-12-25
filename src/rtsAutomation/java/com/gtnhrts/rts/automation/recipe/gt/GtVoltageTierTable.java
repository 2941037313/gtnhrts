package com.gtnhrts.rts.automation.recipe.gt;

import java.util.OptionalInt;

public final class GtVoltageTierTable {
    private static final long[] TIER_VOLTAGES = {32L, 128L, 512L, 2048L, 8192L, 32_768L,
            131_072L, 524_288L, 2_097_152L};
    private GtVoltageTierTable() { }
    /** <=0 returns tier 0; otherwise the smallest voltage tier that can supply the EU/t. */
    public static OptionalInt tierFor(long euPerTick) {
        if (euPerTick <= 0L) return OptionalInt.of(0);
        for (int i = 0; i < TIER_VOLTAGES.length; i++) {
            if (euPerTick <= TIER_VOLTAGES[i]) return OptionalInt.of(i + 1);
        }
        return OptionalInt.empty();
    }
    public static long[] tierVoltages() { return TIER_VOLTAGES.clone(); }
}
