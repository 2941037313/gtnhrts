package com.gtnhrts.rts.autocore.transfer.exec;

/** Pure tick/click bounds for transfer execution. No configuration keys are read here. */
public record TransferExecPolicy(int clickTimeoutTicks, int settleTicks, int maxClicksPerStep,
        int maxSinglePlaceClicks, int cursorResolveTicks, int maxCachedRuns) {
    public TransferExecPolicy {
        if (clickTimeoutTicks <= 0 || settleTicks < 0 || maxClicksPerStep <= 0 || maxSinglePlaceClicks <= 0
                || cursorResolveTicks <= 0 || maxCachedRuns <= 0) throw new IllegalArgumentException("exec policy");
        if (maxSinglePlaceClicks > maxClicksPerStep) throw new IllegalArgumentException("single place budget exceeds per-step budget");
    }
    public static TransferExecPolicy defaults() { return new TransferExecPolicy(20, 2, 10, 8, 10, 16); }
}
