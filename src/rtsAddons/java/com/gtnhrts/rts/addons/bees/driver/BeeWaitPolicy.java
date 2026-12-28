package com.gtnhrts.rts.addons.bees.driver;

/**
 * Tick-only polling/wait bounds; no wall clock and no product/mutation prediction. The earliest
 * optional review tick is only a caller-supplied visible estimate and is clamped to the
 * configured check window and the deterministic wait deadline.
 */
public record BeeWaitPolicy(int minCheckTicks, int maxCheckTicks, long maxWaitTicks) {
    public BeeWaitPolicy {
        if (minCheckTicks <= 0 || maxCheckTicks < minCheckTicks || maxWaitTicks < 0)
            throw new IllegalArgumentException("invalid bee wait policy");
    }

    public static BeeWaitPolicy forDriver(int maxWaitTicks) {
        if (maxWaitTicks < 1) throw new IllegalArgumentException("maxWaitTicks must be >= 1");
        int min = Math.min(20, maxWaitTicks);
        int max = Math.min(200, maxWaitTicks);
        return new BeeWaitPolicy(min, Math.max(min, max), maxWaitTicks);
    }

    /**
     * Deadline is {@code waitStartedTick + maxWaitTicks}; candidate is clamped into the
     * [minCheckTicks,maxCheckTicks] window and then to the wait deadline.
     */
    public long wakeAt(long waitStartedTick, long now, long earliestReviewTick) {
        if (waitStartedTick < 0 || now < waitStartedTick) throw new IllegalArgumentException("invalid wait ticks");
        long deadline = saturatedAdd(waitStartedTick, maxWaitTicks);
        long windowStart = saturatedAdd(waitStartedTick, minCheckTicks);
        long windowEnd = saturatedAdd(now, maxCheckTicks);
        if (now >= deadline) return deadline;
        long candidate = earliestReviewTick > now ? earliestReviewTick : windowStart;
        if (candidate < windowStart) candidate = windowStart;
        if (candidate > windowEnd) candidate = windowEnd;
        if (candidate < now) candidate = windowEnd;
        return Math.min(deadline, candidate);
    }

    public long wakeAt(long waitStartedTick, long now) { return wakeAt(waitStartedTick, now, -1L); }

    public boolean exhausted(long waitStartedTick, long now) {
        return now >= saturatedAdd(waitStartedTick, maxWaitTicks);
    }

    private static long saturatedAdd(long left, long right) {
        if (right > 0 && left > Long.MAX_VALUE - right) return Long.MAX_VALUE;
        return left + right;
    }
}
