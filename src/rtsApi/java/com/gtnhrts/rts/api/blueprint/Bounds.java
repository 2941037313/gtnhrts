package com.gtnhrts.rts.api.blueprint;

import java.util.Objects;

/**
 * Inclusive normalized bounds: {@code min} is the minimum corner and {@code size} is the positive
 * extent per axis ({@code max - min + 1}). Reverse selections are normalized by
 * {@link FirstCorner#normalize()}.
 */
public record Bounds(GridPos min, GridPos size) {

    public Bounds {
        Objects.requireNonNull(min, "min");
        Objects.requireNonNull(size, "size");
        if (size.x() < 1 || size.y() < 1 || size.z() < 1) {
            throw new IllegalArgumentException("bounds size must be >= 1 on every axis");
        }
    }
}
