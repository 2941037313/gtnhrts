package com.gtnhrts.rts.api.resource;

import java.util.Objects;

/** Exact fluid identity measured in mB; normalizedNbt is normalized by P030. */
public record FluidKey(String fluidName, String normalizedNbt) implements ResourceKey {

    public FluidKey {
        Objects.requireNonNull(fluidName, "fluidName");
        if (fluidName.isEmpty()) {
            throw new IllegalArgumentException("fluidName must not be empty");
        }
        Objects.requireNonNull(normalizedNbt, "normalizedNbt");
    }

    public static FluidKey of(String fluidName, String normalizedNbt) {
        return new FluidKey(fluidName, normalizedNbt);
    }

    @Override
    public ResourceKind kind() {
        return ResourceKind.FLUID;
    }

    @Override
    public Unit unit() {
        return Unit.MB;
    }

    @Override
    public String canonical() {
        return "f:" + fluidName.length() + ":" + fluidName + ":"
                + normalizedNbt.length() + ":" + normalizedNbt;
    }
}
