package com.gtnhrts.rts.ui.kit.theme;

import com.gtnhrts.rts.api.ui.ThemeTokens;

/** Tick-based animation durations; disabled themes produce only zero-duration transitions. */
public record MotionSpec(boolean enabled, int fastTicks, int normalTicks, int slowTicks) {

    public static MotionSpec of(ThemeTokens tokens) {
        boolean enabled = tokens == null || tokens.animation();
        return enabled ? new MotionSpec(true, 2, 4, 8) : new MotionSpec(false, 0, 0, 0);
    }
}
