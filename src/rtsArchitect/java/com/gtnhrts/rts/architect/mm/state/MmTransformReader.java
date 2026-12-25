package com.gtnhrts.rts.architect.mm.state;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.Transform;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Maps MM {@code forward}/{@code up}/{@code mirrorMask} fields onto the frozen P006 24x8 domain
 * without guessing. The 24 rotations are exactly the ordered pairs of perpendicular cardinal
 * faces (6 choices of forward x 4 perpendicular choices of up); mirrorMask is 0..7. Missing or
 * inconsistent fields yield an invalid result, never a default orientation.
 */
public final class MmTransformReader {

    public static final int MIRROR_MASK_MAX = 7;

    private MmTransformReader() {
    }

    /** Parses the enum name case-insensitively after trimming; anything else is unknown. */
    public static Optional<Face> parseFace(String text) {
        if (text == null) {
            return Optional.empty();
        }
        String normalized = text.trim().toUpperCase(Locale.ROOT);
        for (Face face : Face.values()) {
            if (face.name().equals(normalized)) {
                return Optional.of(face);
            }
        }
        return Optional.empty();
    }

    /**
     * Returns an empty reason when valid, otherwise one of {@code unknownForward},
     * {@code unknownUp}, {@code notOrthogonal}, {@code mirrorMaskOutOfRange}.
     */
    public static String problem(String forward, String up, int mirrorMask) {
        Optional<Face> forwardFace = parseFace(forward);
        if (forwardFace.isEmpty()) {
            return "unknownForward";
        }
        Optional<Face> upFace = parseFace(up);
        if (upFace.isEmpty()) {
            return "unknownUp";
        }
        if (mirrorMask < 0 || mirrorMask > MIRROR_MASK_MAX) {
            return "mirrorMaskOutOfRange";
        }
        if (!orthogonal(forwardFace.get(), upFace.get())) {
            return "notOrthogonal";
        }
        return "";
    }

    /** Returns the validated RTS transform or empty for any unknown/invalid MM transform. */
    public static Optional<Transform> read(String forward, String up, int mirrorMask) {
        if (!problem(forward, up, mirrorMask).isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Transform(parseFace(forward).orElseThrow(), parseFace(up).orElseThrow(), mirrorMask));
    }

    public static boolean isValid(Transform transform) {
        if (transform == null) {
            return false;
        }
        return problem(transform.forward().name(), transform.up().name(), transform.mirrorMask()).isEmpty();
    }

    /**
     * Non-null placeholder for denied/unavailable MmState snapshots. It is a syntactically valid
     * rotation but carries no observation and must never be used when deniedReasons is non-empty.
     */
    public static Transform placeholder() {
        return new Transform(Face.NORTH, Face.UP, 0);
    }

    private static boolean orthogonal(Face forward, Face up) {
        return !Objects.equals(forward, up) && !Objects.equals(forward, opposite(up));
    }

    private static Face opposite(Face face) {
        return switch (face) {
            case UP -> Face.DOWN;
            case DOWN -> Face.UP;
            case NORTH -> Face.SOUTH;
            case SOUTH -> Face.NORTH;
            case WEST -> Face.EAST;
            case EAST -> Face.WEST;
        };
    }
}
