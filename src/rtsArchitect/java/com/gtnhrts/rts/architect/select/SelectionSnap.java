package com.gtnhrts.rts.architect.select;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** Pure snap rules; the workspace applies loaded/world-height/limit validation after snapping. */
public final class SelectionSnap {
    private SelectionSnap() {
    }

    public static GridPos apply(GridPos hit, Face face, SnapMode mode, SelectionBox reference) {
        Objects.requireNonNull(hit, "hit");
        Objects.requireNonNull(mode, "mode");
        if (mode == SnapMode.FACE_ADJACENT) {
            if (face == null) {
                throw new IllegalArgumentException("FACE_ADJACENT requires a hit face");
            }
            return neighbor(hit, face);
        }
        if (mode == SnapMode.SELECTION_EDGE && reference != null) {
            GridPos min = reference.min();
            GridPos max = reference.max();
            return new GridPos(snapAxis(hit.x(), min.x(), max.x()), snapAxis(hit.y(), min.y(), max.y()),
                    snapAxis(hit.z(), min.z(), max.z()));
        }
        return hit;
    }

    public static GridPos neighbor(GridPos pos, Face face) {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(face, "face");
        return switch (face) {
            case DOWN -> new GridPos(pos.x(), pos.y() - 1, pos.z());
            case UP -> new GridPos(pos.x(), pos.y() + 1, pos.z());
            case NORTH -> new GridPos(pos.x(), pos.y(), pos.z() - 1);
            case SOUTH -> new GridPos(pos.x(), pos.y(), pos.z() + 1);
            case WEST -> new GridPos(pos.x() - 1, pos.y(), pos.z());
            case EAST -> new GridPos(pos.x() + 1, pos.y(), pos.z());
        };
    }

    private static int snapAxis(int value, int min, int max) {
        if (Math.abs((long) value - min) <= 1L) return min;
        if (Math.abs((long) value - max) <= 1L) return max;
        return value;
    }
}
