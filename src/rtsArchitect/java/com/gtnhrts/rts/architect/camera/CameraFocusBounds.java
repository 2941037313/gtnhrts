package com.gtnhrts.rts.architect.camera;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.Objects;

/**
 * Read-only clamp bounds derived from a P029 snapshot's loaded blocks/height. Building bounds never
 * loads a chunk or asks the world for missing blocks; focus is clamped by integer coordinates.
 */
public record CameraFocusBounds(int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
    public CameraFocusBounds {
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("invalid camera focus bounds");
        }
    }

    public static CameraFocusBounds fromSnapshot(WorldSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (BlockView block : snapshot.blocks()) {
            if (block == null || !block.loaded()) {
                continue;
            }
            minX = Math.min(minX, block.pos().x());
            maxX = Math.max(maxX, block.pos().x());
            minY = Math.min(minY, block.pos().y());
            maxY = Math.max(maxY, block.pos().y());
            minZ = Math.min(minZ, block.pos().z());
            maxZ = Math.max(maxZ, block.pos().z());
        }
        if (minX == Integer.MAX_VALUE) {
            var fallback = snapshot.player().feet().pos();
            return new CameraFocusBounds(fallback.x(), fallback.x(), fallback.y(), fallback.y(),
                    fallback.z(), fallback.z());
        }
        return new CameraFocusBounds(minX, maxX, minY, maxY, minZ, maxZ);
    }

    public GridPos clamp(GridPos requested) {
        Objects.requireNonNull(requested, "requested");
        int x = Math.max(minX, Math.min(maxX, requested.x()));
        int y = Math.max(minY, Math.min(maxY, requested.y()));
        int z = Math.max(minZ, Math.min(maxZ, requested.z()));
        return new GridPos(x, y, z);
    }

    public boolean contains(GridPos pos) {
        return pos != null && pos.x() >= minX && pos.x() <= maxX && pos.y() >= minY && pos.y() <= maxY
                && pos.z() >= minZ && pos.z() <= maxZ;
    }
}
