package com.gtnhrts.rts.api.exploration;

import com.gtnhrts.rts.api.world.BlockPos;
import java.util.Objects;
import java.util.Optional;

/**
 * Inclusive axis-aligned box of block coordinates. The dimension is carried by the
 * surrounding request, deposit or snapshot, never by this value.
 */
public record ScanScope(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {

    public ScanScope {
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("ScanScope min corner must not exceed max corner");
        }
    }

    /** Builds a normalized box from any two corners. */
    public static ScanScope between(BlockPos first, BlockPos second) {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
        return new ScanScope(
                Math.min(first.x(), second.x()), Math.min(first.y(), second.y()), Math.min(first.z(), second.z()),
                Math.max(first.x(), second.x()), Math.max(first.y(), second.y()), Math.max(first.z(), second.z()));
    }

    public static ScanScope of(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return new ScanScope(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** Single-block box. */
    public static ScanScope at(BlockPos pos) {
        Objects.requireNonNull(pos, "pos");
        return new ScanScope(pos.x(), pos.y(), pos.z(), pos.x(), pos.y(), pos.z());
    }

    /** Number of block positions, saturated at {@link Long#MAX_VALUE}. */
    public long volume() {
        long dx = (long) maxX - (long) minX + 1L;
        long dy = (long) maxY - (long) minY + 1L;
        long dz = (long) maxZ - (long) minZ + 1L;
        if (dx > Long.MAX_VALUE / dy) {
            return Long.MAX_VALUE;
        }
        long area = dx * dy;
        if (area > Long.MAX_VALUE / dz) {
            return Long.MAX_VALUE;
        }
        return area * dz;
    }

    public boolean contains(BlockPos pos) {
        Objects.requireNonNull(pos, "pos");
        return pos.x() >= minX && pos.x() <= maxX && pos.y() >= minY && pos.y() <= maxY
                && pos.z() >= minZ && pos.z() <= maxZ;
    }

    public boolean contains(ScanScope other) {
        Objects.requireNonNull(other, "other");
        return other.minX >= minX && other.maxX <= maxX && other.minY >= minY && other.maxY <= maxY
                && other.minZ >= minZ && other.maxZ <= maxZ;
    }

    public boolean intersects(ScanScope other) {
        Objects.requireNonNull(other, "other");
        return minX <= other.maxX && maxX >= other.minX && minY <= other.maxY && maxY >= other.minY
                && minZ <= other.maxZ && maxZ >= other.minZ;
    }

    public Optional<ScanScope> intersection(ScanScope other) {
        Objects.requireNonNull(other, "other");
        if (!intersects(other)) {
            return Optional.empty();
        }
        return Optional.of(new ScanScope(Math.max(minX, other.minX), Math.max(minY, other.minY),
                Math.max(minZ, other.minZ), Math.min(maxX, other.maxX), Math.min(maxY, other.maxY),
                Math.min(maxZ, other.maxZ)));
    }
}
