package com.gtnhrts.rts.addons.exploration.mining;

/** Immutable run thresholds; every guard reads these values instead of scattered magic numbers. */
public record MiningPolicy(int maxOreBlocks, int maxTicks, int noProgressTicks, int maxNoProgressWindows,
        int minFreeSlots, int toolDurabilityReserve, int maxRechecks, int retreatTimeoutTicks) {
    public MiningPolicy {
        if (maxOreBlocks < 1 || maxOreBlocks > 4096) throw new IllegalArgumentException("maxOreBlocks out of range");
        if (maxTicks < 1 || maxTicks > 20_000_000) throw new IllegalArgumentException("maxTicks out of range");
        if (noProgressTicks < 1 || noProgressTicks > 1_000_000) {
            throw new IllegalArgumentException("noProgressTicks out of range");
        }
        if (maxNoProgressWindows < 1 || maxNoProgressWindows > 1000) {
            throw new IllegalArgumentException("maxNoProgressWindows out of range");
        }
        if (minFreeSlots < 0 || minFreeSlots > 64) throw new IllegalArgumentException("minFreeSlots out of range");
        if (toolDurabilityReserve < 0 || toolDurabilityReserve > 1_000_000) {
            throw new IllegalArgumentException("toolDurabilityReserve out of range");
        }
        if (maxRechecks < 0 || maxRechecks > 1000) throw new IllegalArgumentException("maxRechecks out of range");
        if (retreatTimeoutTicks < 1 || retreatTimeoutTicks > 1_000_000) {
            throw new IllegalArgumentException("retreatTimeoutTicks out of range");
        }
    }

    public static MiningPolicy standard() {
        return new MiningPolicy(64, 12_000, 200, 3, 4, 8, 3, 600);
    }
}
