package com.gtnhrts.rts.ui.core.runtime;

/** Tunable runtime limits; defaults are 16 back entries and 200 ticks of command acknowledgement time. */
public record UiRuntimeConfig(int maxBackStack, long commandTimeoutTicks) {
    public static final int DEFAULT_MAX_BACK_STACK = 16;
    public static final long DEFAULT_COMMAND_TIMEOUT_TICKS = 200L;

    public UiRuntimeConfig {
        if (maxBackStack < 1 || commandTimeoutTicks < 1L) {
            throw new IllegalArgumentException("maxBackStack and commandTimeoutTicks must be positive");
        }
    }

    public static UiRuntimeConfig standard() {
        return new UiRuntimeConfig(DEFAULT_MAX_BACK_STACK, DEFAULT_COMMAND_TIMEOUT_TICKS);
    }
}
