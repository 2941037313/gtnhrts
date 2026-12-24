package com.gtnhrts.rts.core.sched;

/** Per-tick service budget; millisecond budget is disabled when maxMillisPerTick is zero. */
public record SchedulerConfig(int maxServiceUnitsPerTick, long maxMillisPerTick) {
    public SchedulerConfig {
        if (maxServiceUnitsPerTick < 1 || maxMillisPerTick < 0L) {
            throw new IllegalArgumentException("maxServiceUnitsPerTick must be >=1 and maxMillisPerTick >=0");
        }
    }
    public static SchedulerConfig standard() { return new SchedulerConfig(64, 2L); }
}
