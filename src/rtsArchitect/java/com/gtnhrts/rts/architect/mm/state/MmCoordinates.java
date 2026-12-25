package com.gtnhrts.rts.architect.mm.state;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;

/**
 * Read-only coordinate projection in one explicit dimension. Coordinates are null-safe optional
 * (MM may have no selection); present coordinates must be within the integer-safe world limit.
 * {@code arraySpan} is preserved verbatim. Same-dimension comparison against the player/snapshot
 * happens in {@link MmRangeCheck}; this type records which dimension the coordinates belong to.
 */
public final class MmCoordinates {

    /** Integer-safe Minecraft world coordinate magnitude; values outside are denied, never clamped. */
    public static final int WORLD_COORDINATE_LIMIT = 30_000_000;

    public record Result(boolean valid, int dimension, Optional<GridPos> coordA, Optional<GridPos> coordB,
            Optional<GridPos> coordC, Optional<GridPos> arraySpan, List<String> notes) {

        public Result {
            Objects.requireNonNull(coordA, "coordA");
            Objects.requireNonNull(coordB, "coordB");
            Objects.requireNonNull(coordC, "coordC");
            Objects.requireNonNull(arraySpan, "arraySpan");
            Objects.requireNonNull(notes, "notes");
            List<String> copy = new ArrayList<>();
            for (String note : notes) {
                copy.add(Objects.requireNonNull(note, "note"));
            }
            Collections.sort(copy);
            notes = List.copyOf(copy);
        }
    }

    private MmCoordinates() {
    }

    public static Result resolve(MmSelection selection, int dimension) {
        return resolve(selection, dimension, WORLD_COORDINATE_LIMIT);
    }

    public static Result resolve(MmSelection selection, int dimension, int coordinateLimit) {
        Objects.requireNonNull(selection, "selection");
        if (coordinateLimit < 0) {
            throw new IllegalArgumentException("coordinateLimit must be >= 0");
        }
        TreeSet<String> notes = new TreeSet<>();
        check(selection.coordA(), "coordA", coordinateLimit, notes);
        check(selection.coordB(), "coordB", coordinateLimit, notes);
        check(selection.coordC(), "coordC", coordinateLimit, notes);
        return new Result(notes.isEmpty(), dimension, selection.coordA(), selection.coordB(), selection.coordC(),
                selection.arraySpan(), new ArrayList<>(notes));
    }

    private static void check(Optional<GridPos> coordinate, String name, int limit, TreeSet<String> notes) {
        if (coordinate.isEmpty()) {
            return;
        }
        GridPos pos = coordinate.get();
        if (Math.abs((long) pos.x()) > limit || Math.abs((long) pos.y()) > limit
                || Math.abs((long) pos.z()) > limit) {
            notes.add("coordinateOutOfRange:" + name);
        }
    }
}
