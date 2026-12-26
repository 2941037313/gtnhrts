package com.gtnhrts.rts.addons.crops.driver;

/** Bounded wait wake policy; never guesses maturity and never busy-polls before minCheckTicks. */
public record CropWaitPolicy(int minCheckTicks, int maxCheckTicks, int maxWaitTicks) {
    public CropWaitPolicy {
        if (minCheckTicks < 1 || maxCheckTicks < minCheckTicks || maxWaitTicks < maxCheckTicks
                || maxWaitTicks > 20_000_000) {
            throw new IllegalArgumentException("invalid wait policy bounds");
        }
    }

    public static CropWaitPolicy standard() {
        return new CropWaitPolicy(20, 200, 2400);
    }

    public long wakeAt(long tick, long earliestReview) {
        long min = tick + minCheckTicks;
        long max = tick + maxCheckTicks;
        return Math.max(min, Math.min(max, earliestReview));
    }
}
