package com.gtnhrts.rts.api.world;

import java.util.Objects;

public record ViewScope(int dimension, WorldPos center, int radius) {

    public ViewScope {
        Objects.requireNonNull(center, "center");
        if (radius < 0) {
            throw new IllegalArgumentException("radius must be >= 0");
        }
    }
}
