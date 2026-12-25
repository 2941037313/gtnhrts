package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** Six-bit connection mask utilities; bit order is the frozen Face declaration order. */
public final class WireConnections {

    public static final int ALL = 0x3f;

    private WireConnections() {
    }

    public static int bit(Face face) {
        return 1 << Objects.requireNonNull(face, "face").ordinal();
    }

    public static Face opposite(Face face) {
        return switch (Objects.requireNonNull(face, "face")) {
            case DOWN -> Face.UP;
            case UP -> Face.DOWN;
            case NORTH -> Face.SOUTH;
            case SOUTH -> Face.NORTH;
            case WEST -> Face.EAST;
            case EAST -> Face.WEST;
        };
    }

    /** Unit delta from a cell toward the given face. */
    public static GridPos delta(Face face) {
        return switch (Objects.requireNonNull(face, "face")) {
            case DOWN -> new GridPos(0, -1, 0);
            case UP -> new GridPos(0, 1, 0);
            case NORTH -> new GridPos(0, 0, -1);
            case SOUTH -> new GridPos(0, 0, 1);
            case WEST -> new GridPos(-1, 0, 0);
            case EAST -> new GridPos(1, 0, 0);
        };
    }

    public static GridPos neighbor(GridPos pos, Face face) {
        Objects.requireNonNull(pos, "pos");
        GridPos d = delta(face);
        return new GridPos(pos.x() + d.x(), pos.y() + d.y(), pos.z() + d.z());
    }

    /** Face from {@code from} toward {@code to} if they are 6-adjacent, otherwise null. */
    public static Face direction(GridPos from, GridPos to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        long dx = (long) to.x() - from.x();
        long dy = (long) to.y() - from.y();
        long dz = (long) to.z() - from.z();
        if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) != 1L) {
            return null;
        }
        if (dx == 1) {
            return Face.EAST;
        }
        if (dx == -1) {
            return Face.WEST;
        }
        if (dy == 1) {
            return Face.UP;
        }
        if (dy == -1) {
            return Face.DOWN;
        }
        return dz == 1 ? Face.SOUTH : Face.NORTH;
    }

    /** Bit at {@code from} pointing to adjacent {@code to}; zero when not adjacent. */
    public static int edge(GridPos from, GridPos to) {
        Face face = direction(from, to);
        return face == null ? 0 : bit(face);
    }

    public static int count(int mask) {
        requireMask(mask);
        return Integer.bitCount(mask);
    }

    public static boolean has(int mask, Face face) {
        requireMask(mask);
        return (mask & bit(face)) != 0;
    }

    public static int with(int mask, Face face) {
        requireMask(mask);
        return mask | bit(face);
    }

    public static int without(int mask, Face face) {
        requireMask(mask);
        return mask & ~bit(face);
    }

    /** True for exactly two opposite bits. */
    public static boolean isStraight(int mask) {
        requireMask(mask);
        if (Integer.bitCount(mask) != 2) {
            return false;
        }
        for (Face face : Face.values()) {
            if ((mask & bit(face)) != 0) {
                return (mask & bit(opposite(face))) != 0;
            }
        }
        return false;
    }

    /** True for exactly two non-opposite bits. */
    public static boolean isCorner(int mask) {
        requireMask(mask);
        return Integer.bitCount(mask) == 2 && !isStraight(mask);
    }

    public static int requireMask(int mask) {
        if (mask < 0 || mask > ALL) {
            throw new IllegalArgumentException("connection mask must be in [0, 63]");
        }
        return mask;
    }
}
