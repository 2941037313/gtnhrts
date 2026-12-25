package com.gtnhrts.rts.autocore.plan.batch;

/** Arithmetic-only limits owned by P058; task/budget limits remain P057/P062 concerns. */
public record BatchLimits(int maxBatchesPerStage, int maxShards, int maxSlotUnits) {

    public static final int STANDARD_MAX_BATCHES_PER_STAGE = 4096;
    public static final int STANDARD_MAX_SHARDS = 32;
    public static final int STANDARD_MAX_SLOT_UNITS = 1024;

    public BatchLimits {
        if (maxBatchesPerStage <= 0 || maxShards <= 0 || maxSlotUnits <= 0) {
            throw new IllegalArgumentException("batch limits must all be > 0");
        }
    }

    public static BatchLimits standard() {
        return new BatchLimits(STANDARD_MAX_BATCHES_PER_STAGE, STANDARD_MAX_SHARDS,
                STANDARD_MAX_SLOT_UNITS);
    }
}
