package com.gtnhrts.rts.architect.blueprint.capture;

import com.gtnhrts.rts.api.blueprint.BlueprintLimits;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.world.BlockPos;
import java.util.Objects;

/**
 * In-memory capture request. The first/second corners are kept verbatim for diagnostics; bounds
 * are normalized so reverse selections produce the same size/local coordinates/blueprint.
 */
public record CaptureRequest(int dimension, BlockPos firstCorner, BlockPos secondCorner, String sourceName,
        BlueprintLimits limits) {

    public CaptureRequest {
        Objects.requireNonNull(firstCorner, "firstCorner");
        Objects.requireNonNull(secondCorner, "secondCorner");
        Objects.requireNonNull(sourceName, "sourceName");
        Objects.requireNonNull(limits, "limits");
        if (sourceName.length() > 256 || sourceName.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
            throw new IllegalArgumentException("sourceName must be 0..256 printable characters before sanitizing");
        }
    }

    public Bounds bounds() {
        return Bounds.normalize(firstCorner, secondCorner);
    }

    /**
     * World-to-local mapping. Size components are long so extents are checked as limits before
     * any int conversion; invalid dimensions are rejected rather than truncated.
     */
    public record Bounds(BlockPos min, BlockPos max, long sizeX, long sizeY, long sizeZ) {

        public Bounds {
            Objects.requireNonNull(min, "min");
            Objects.requireNonNull(max, "max");
            if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) {
                throw new IllegalArgumentException("size must be positive");
            }
        }

        public static Bounds normalize(BlockPos first, BlockPos second) {
            Objects.requireNonNull(first, "first");
            Objects.requireNonNull(second, "second");
            int minX = Math.min(first.x(), second.x());
            int minY = Math.min(first.y(), second.y());
            int minZ = Math.min(first.z(), second.z());
            int maxX = Math.max(first.x(), second.x());
            int maxY = Math.max(first.y(), second.y());
            int maxZ = Math.max(first.z(), second.z());
            long sx = (long) maxX - (long) minX + 1L;
            long sy = (long) maxY - (long) minY + 1L;
            long sz = (long) maxZ - (long) minZ + 1L;
            return new Bounds(new BlockPos(minX, minY, minZ), new BlockPos(maxX, maxY, maxZ), sx, sy, sz);
        }

        public long volume() {
            if (sizeX > Long.MAX_VALUE / sizeY) {
                return Long.MAX_VALUE;
            }
            long product = sizeX * sizeY;
            if (product > Long.MAX_VALUE / sizeZ) {
                return Long.MAX_VALUE;
            }
            return product * sizeZ;
        }

        public GridPos local(BlockPos world) {
            Objects.requireNonNull(world, "world");
            long lx = (long) world.x() - min.x();
            long ly = (long) world.y() - min.y();
            long lz = (long) world.z() - min.z();
            if (lx < 0 || ly < 0 || lz < 0 || lx >= sizeX || ly >= sizeY || lz >= sizeZ) {
                throw new IllegalArgumentException("world position outside capture bounds");
            }
            return new GridPos((int) lx, (int) ly, (int) lz);
        }

        public GridPos localSize() {
            return new GridPos((int) sizeX, (int) sizeY, (int) sizeZ);
        }
    }
}
