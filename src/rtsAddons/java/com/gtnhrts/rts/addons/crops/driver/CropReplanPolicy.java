package com.gtnhrts.rts.addons.crops.driver;

/** Bounded replanning/no-progress budgets; default from P124. */
public record CropReplanPolicy(int maxReplans, int noProgressRounds) {
    public CropReplanPolicy {
        if (maxReplans < 0 || maxReplans > 1000 || noProgressRounds < 1 || noProgressRounds > 1000) {
            throw new IllegalArgumentException("invalid replan policy bounds");
        }
    }

    public static CropReplanPolicy standard() {
        return new CropReplanPolicy(3, 3);
    }
}
