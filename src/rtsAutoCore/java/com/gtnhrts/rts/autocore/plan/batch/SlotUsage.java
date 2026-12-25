package com.gtnhrts.rts.autocore.plan.batch;

/** Per-batch physical slot and millibucket requirements (never multiplied by batches). */
public record SlotUsage(
        int itemInSlots,
        int itemOutSlots,
        int fluidInSlots,
        int fluidOutSlots,
        int fluidInMb,
        int fluidOutMb) {

    public SlotUsage {
        if (itemInSlots < 0 || itemOutSlots < 0 || fluidInSlots < 0 || fluidOutSlots < 0
                || fluidInMb < 0 || fluidOutMb < 0) {
            throw new IllegalArgumentException("slot usage and millibuckets must be >= 0");
        }
    }
}
