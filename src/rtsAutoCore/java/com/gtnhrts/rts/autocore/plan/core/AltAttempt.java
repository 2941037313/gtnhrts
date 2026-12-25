package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.Objects;

/** One alternative/slot attempt retained as factual evidence for P063. */
public record AltAttempt(ResourceKey resource, int required, boolean success, String reason) {

    public AltAttempt {
        Objects.requireNonNull(resource, "resource");
        if (required < 0) {
            throw new IllegalArgumentException("required must be >= 0");
        }
        Objects.requireNonNull(reason, "reason");
        if (reason.isBlank()) {
            throw new IllegalArgumentException("reason must not be blank");
        }
    }
}
