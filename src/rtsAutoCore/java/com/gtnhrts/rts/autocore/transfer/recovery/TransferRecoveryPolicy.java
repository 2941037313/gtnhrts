package com.gtnhrts.rts.autocore.transfer.recovery;

/** Pure bounded recovery policy; no configuration keys, threads or wall clock. */
public record TransferRecoveryPolicy(int maxSteps, long reopenTimeoutTicks, int maxReopenAttempts) {
    public TransferRecoveryPolicy {
        if (maxSteps <= 0 || reopenTimeoutTicks <= 0L || maxReopenAttempts <= 0) throw new IllegalArgumentException("recovery policy bounds");
    }
    public static TransferRecoveryPolicy standard() { return new TransferRecoveryPolicy(256, 100L, 2); }
}
