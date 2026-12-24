package com.gtnhrts.rts.api.resource;

import java.util.Objects;

/** Non-negative amount bound to the key's canonical unit. */
public record ResourceAmount(ResourceKey key, long amount, Unit unit) {

    public ResourceAmount {
        Objects.requireNonNull(key, "key");
        if (amount < 0) {
            throw new IllegalArgumentException("amount must be >= 0");
        }
        Objects.requireNonNull(unit, "unit");
        if (unit != key.unit()) {
            throw new IllegalArgumentException("unit must match key.unit()");
        }
    }

    public static ResourceAmount items(ItemKey key, long count) {
        Objects.requireNonNull(key, "key");
        return new ResourceAmount(key, count, Unit.COUNT);
    }

    public static ResourceAmount fluid(FluidKey key, long mb) {
        Objects.requireNonNull(key, "key");
        return new ResourceAmount(key, mb, Unit.MB);
    }
}
