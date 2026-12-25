package com.gtnhrts.rts.architect.select;

import com.gtnhrts.rts.api.blueprint.Bounds;

/** Inclusive size triple; each axis positive, volume is checked against SelectionLimits. */
public record SelectionSize(int x, int y, int z) {
    public SelectionSize {
        if (x < 1 || y < 1 || z < 1) {
            throw new IllegalArgumentException("selection size must be positive on every axis");
        }
    }

    public static SelectionSize fromBounds(Bounds bounds) {
        return new SelectionSize(bounds.size().x(), bounds.size().y(), bounds.size().z());
    }

    public long volume() {
        return (long) x * (long) y * (long) z;
    }

    public boolean within(int maxDim, int maxCells) {
        return x <= maxDim && y <= maxDim && z <= maxDim && volume() <= maxCells;
    }
}
