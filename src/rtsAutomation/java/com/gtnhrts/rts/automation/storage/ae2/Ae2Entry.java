package com.gtnhrts.rts.automation.storage.ae2;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Objects;

/** One aggregated network item quantity at an observation tick. ItemKey must come from P030. */
public record Ae2Entry(ItemKey key, long count, long observedAtTick) {

    public Ae2Entry {
        Objects.requireNonNull(key, "key");
        if (count < 0) {
            throw new IllegalArgumentException("count must be >= 0");
        }
        if (observedAtTick < 0) {
            throw new IllegalArgumentException("observedAtTick must be >= 0");
        }
    }
}
