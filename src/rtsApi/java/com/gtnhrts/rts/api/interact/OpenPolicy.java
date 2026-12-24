package com.gtnhrts.rts.api.interact;

/** Timing and retry limits for opening one container window. */
public record OpenPolicy(
        long openTimeoutTicks,
        long syncTimeoutTicks,
        int maxOpenAttempts,
        boolean allowReuse,
        boolean yieldOnPlayerInput) {

    public OpenPolicy {
        if (openTimeoutTicks <= 0) {
            throw new IllegalArgumentException("openTimeoutTicks must be > 0");
        }
        if (syncTimeoutTicks <= 0) {
            throw new IllegalArgumentException("syncTimeoutTicks must be > 0");
        }
        if (maxOpenAttempts <= 0) {
            throw new IllegalArgumentException("maxOpenAttempts must be > 0");
        }
    }

    public static OpenPolicy standard() {
        return new OpenPolicy(100L, 40L, 3, false, true);
    }
}
