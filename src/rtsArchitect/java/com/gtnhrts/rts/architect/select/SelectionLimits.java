package com.gtnhrts.rts.architect.select;

import com.gtnhrts.rts.api.blueprint.BlueprintLimits;

public record SelectionLimits(int maxDim, int maxCells) {
    public SelectionLimits {
        if (maxDim < 1 || maxCells < 1) {
            throw new IllegalArgumentException("selection limits must be positive");
        }
    }

    public static SelectionLimits standard() {
        return new SelectionLimits(BlueprintLimits.MAX_DIM, BlueprintLimits.MAX_CELLS);
    }

    public boolean accepts(SelectionSize size) {
        return size != null && size.within(maxDim, maxCells);
    }

    public boolean acceptsBounds(com.gtnhrts.rts.api.blueprint.Bounds bounds) {
        return bounds != null && accepts(SelectionSize.fromBounds(bounds));
    }

    public boolean acceptsDimensions(int x, int y, int z) {
        return x >= 1 && y >= 1 && z >= 1 && x <= maxDim && y <= maxDim && z <= maxDim
                && (long) x * (long) y * (long) z <= maxCells;
    }
}
