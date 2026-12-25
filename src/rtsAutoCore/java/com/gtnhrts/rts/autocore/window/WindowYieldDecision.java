package com.gtnhrts.rts.autocore.window;

import java.util.Objects;

/** Player-takeover yield result; never clicks, closes or claims the cursor contents were stored. */
public record WindowYieldDecision(WindowPhase phase, String trigger, boolean abortedPending,
        boolean cursorPending, boolean cursorBlocked, String code, String messageKey) {
    public WindowYieldDecision {
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(trigger, "trigger");
        if (trigger.isEmpty()) throw new IllegalArgumentException("trigger");
    }
}
