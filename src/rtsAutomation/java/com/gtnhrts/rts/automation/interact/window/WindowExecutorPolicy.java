package com.gtnhrts.rts.automation.interact.window;

/** Tick-based limits only; wall clock and sleep are never used. */
public record WindowExecutorPolicy(long clickTimeoutTicks, long closeTimeoutTicks, int maxSnapshotAgeTicks, int maxSeenOps, int defaultMaxReachMm) {
    public WindowExecutorPolicy {
        if (clickTimeoutTicks <= 0 || closeTimeoutTicks <= 0 || maxSnapshotAgeTicks < 0 || maxSeenOps <= 0 || defaultMaxReachMm <= 0)
            throw new IllegalArgumentException("invalid window executor policy");
    }
    public static WindowExecutorPolicy defaults() { return new WindowExecutorPolicy(20L, 10L, 2, 256, 4500); }
}
