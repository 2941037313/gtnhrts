package com.gtnhrts.rts.api.plan;

import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.Objects;

/** Positive resource target for a planning request. */
public record Goal(ResourceKey key, int amount) {

    public Goal {
        Objects.requireNonNull(key, "key");
        if (amount <= 0) {
            throw new IllegalArgumentException("goal amount must be > 0");
        }
    }
}
