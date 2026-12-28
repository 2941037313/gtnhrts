package com.gtnhrts.rts.architect.build.diag;

import java.util.Objects;

/** Cell progress from confirmed receipts plus read-back; sent/clicked never enters completed. */
public record BuildProgress(String planId, String planHash, int totalSteps, int totalCells, int completed,
        int matched, int remaining, int blocked, int failed, boolean stale, long revision, long tick) {
    public BuildProgress {
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(planHash, "planHash");
        if (planId.isBlank() || planHash.isBlank() || totalSteps < 0 || totalCells < 0 || completed < 0
                || matched < 0 || remaining < 0 || blocked < 0 || failed < 0 || revision < 0 || tick < 0
                || matched + remaining != totalCells || completed != matched) {
            throw new IllegalArgumentException("invalid progress");
        }
    }
}
