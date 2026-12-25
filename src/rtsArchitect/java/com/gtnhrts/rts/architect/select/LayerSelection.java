package com.gtnhrts.rts.architect.select;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Explicit layer mode. EXCLUDE_BOTTOM is the only place a lowest layer is removed. */
public record LayerSelection(LayerMode mode, int a, int b) {
    public enum LayerMode {
        ALL,
        CURRENT,
        RANGE,
        EXCLUDE_BOTTOM
    }

    public static final LayerSelection ALL = new LayerSelection(LayerMode.ALL, 0, 0);
    public static final LayerSelection CURRENT = new LayerSelection(LayerMode.CURRENT, 0, 0);
    public static final LayerSelection EXCLUDE_BOTTOM = new LayerSelection(LayerMode.EXCLUDE_BOTTOM, 0, 0);

    public LayerSelection {
        Objects.requireNonNull(mode, "mode");
        if (mode == LayerMode.RANGE) {
            if (a > b) {
                throw new IllegalArgumentException("layer range requires a <= b");
            }
        } else {
            a = 0;
            b = 0;
        }
    }

    public static LayerSelection range(int low, int high) {
        return new LayerSelection(LayerMode.RANGE, low, high);
    }

    /** Resolves included Y in [minY,maxY] for the supplied current layer. Empty means empty clip. */
    public List<Integer> resolve(int minY, int maxY, int currentY) {
        if (minY > maxY) return List.of();
        int lo;
        int hi;
        switch (mode) {
            case ALL -> {
                lo = minY;
                hi = maxY;
            }
            case CURRENT -> {
                lo = Math.max(minY, currentY);
                hi = Math.min(maxY, currentY);
            }
            case RANGE -> {
                lo = Math.max(minY, a);
                hi = Math.min(maxY, b);
            }
            case EXCLUDE_BOTTOM -> {
                lo = minY + 1;
                hi = maxY;
            }
            default -> throw new IllegalStateException();
        }
        if (lo > hi) return List.of();
        List<Integer> values = new ArrayList<>(hi - lo + 1);
        for (int y = lo; y <= hi; y++) values.add(y);
        return List.copyOf(values);
    }
}
