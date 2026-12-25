package com.gtnhrts.rts.architect.select;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** A handle anchor; FACE kinds carry an outward normal, CORNER handles have null normal. */
public record SelectionHandle(HandleKind kind, GridPos pos, Face normal) {
    public SelectionHandle {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(pos, "pos");
        if (kind == HandleKind.CORNER) {
            if (normal != null) throw new IllegalArgumentException("corner handle normal must be null");
        } else if (normal == null) {
            throw new IllegalArgumentException("face handle requires a normal");
        }
        if (kind != HandleKind.CORNER && normal != expectedNormal(kind)) {
            throw new IllegalArgumentException("face handle normal mismatch");
        }
    }

    public boolean isCorner() {
        return kind == HandleKind.CORNER;
    }

    public boolean isFace() {
        return kind != HandleKind.CORNER;
    }

    static Face expectedNormal(HandleKind kind) {
        return switch (kind) {
            case FACE_MIN_X -> Face.WEST;
            case FACE_MAX_X -> Face.EAST;
            case FACE_MIN_Y -> Face.DOWN;
            case FACE_MAX_Y -> Face.UP;
            case FACE_MIN_Z -> Face.NORTH;
            case FACE_MAX_Z -> Face.SOUTH;
            case CORNER -> null;
        };
    }
}
