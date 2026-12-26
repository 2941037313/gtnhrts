package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.Objects;

/** One alternative/slot attempt retained as factual evidence for P063, with optional typed outcome. */
public record AltAttempt(ResourceKey resource, int required, boolean success, String reason,
        AlternativeOutcome outcome) {
    /** Backward-compatible legacy constructor: typed outcome stays explicitly UNSPECIFIED. */
    public AltAttempt(ResourceKey resource, int required, boolean success, String reason) {
        this(resource, required, success, reason, AlternativeOutcome.LEGACY_UNSPECIFIED);
    }

    public AltAttempt {
        Objects.requireNonNull(resource, "resource");
        if (required < 0) {
            throw new IllegalArgumentException("required must be >= 0");
        }
        Objects.requireNonNull(reason, "reason");
        if (reason.isBlank()) {
            throw new IllegalArgumentException("reason must not be blank");
        }
        Objects.requireNonNull(outcome, "outcome");
    }
}
