package com.gtnhrts.rts.addons.bees.driver;

/** Explicit bound on observation-driven replans; exhaustion is stable diagnostic 204. */
public record BeeReplanPolicy(int maxReplans) {
    public BeeReplanPolicy {
        if (maxReplans < 0) throw new IllegalArgumentException("maxReplans must be >= 0");
    }

    public static BeeReplanPolicy standard() { return new BeeReplanPolicy(2); }

    public boolean canReplan(int alreadyUsed) {
        if (alreadyUsed < 0) throw new IllegalArgumentException("replan count must be >= 0");
        return alreadyUsed < maxReplans;
    }
}
