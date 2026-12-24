package com.gtnhrts.rts.api.blueprint;

import java.util.Objects;

/**
 * Two selected corners of a box. {@code first} is always retained, even for a reverse selection,
 * while {@link #normalize()} yields the same inclusive bounds for either corner order. No layer is
 * dropped.
 */
public record FirstCorner(GridPos first, GridPos second) {

    public FirstCorner {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
    }

    /**
     * Normalizes both corners to a minimum corner and a positive per-axis size. All intermediate
     * results use {@code long} so extreme corners cannot wrap silently.
     */
    public Bounds normalize() {
        int minX = Math.min(first.x(), second.x());
        int minY = Math.min(first.y(), second.y());
        int minZ = Math.min(first.z(), second.z());
        int maxX = Math.max(first.x(), second.x());
        int maxY = Math.max(first.y(), second.y());
        int maxZ = Math.max(first.z(), second.z());
        long sizeX = (long) maxX - (long) minX + 1L;
        long sizeY = (long) maxY - (long) minY + 1L;
        long sizeZ = (long) maxZ - (long) minZ + 1L;
        if (sizeX > Integer.MAX_VALUE || sizeY > Integer.MAX_VALUE || sizeZ > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("normalized bounds span exceeds the int range");
        }
        return new Bounds(new GridPos(minX, minY, minZ),
                new GridPos((int) sizeX, (int) sizeY, (int) sizeZ));
    }
}
