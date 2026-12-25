package com.gtnhrts.rts.autocore.window;

/** Session-local limits; exceeding either fails closed. */
public record WindowProtocolConfig(int maxTrackedOps, int maxCursorSteps) {
    public WindowProtocolConfig {
        if (maxTrackedOps <= 0 || maxCursorSteps <= 0) {
            throw new IllegalArgumentException("window protocol config limits must be > 0");
        }
    }
    public static WindowProtocolConfig defaults() {
        return new WindowProtocolConfig(256, 8);
    }
}
