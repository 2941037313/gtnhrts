package com.gtnhrts.rts.api.blueprint;

import java.util.Objects;

/**
 * Array descriptor. Each count includes the first copy and the step is the signed offset between
 * adjacent copies; {@code count == 1} places only the first copy. Count bounds, zero-length axes
 * with {@code count > 1}, overlap conflicts and copy limits are validated by P080 with
 * {@code RTS-BLD-004/005/007}; the record itself only requires a non-null step so invalid
 * descriptors can be diagnosed by the planner instead of being folded or guessed here.
 */
public record ArraySpec(int countX, int countY, int countZ, GridPos step, boolean allowOverlap) {

    /** Maximum value of any single axis count. */
    public static final int MAX_ARRAY_AXIS = 256;
    /** Maximum product of the three axis counts. */
    public static final int MAX_ARRAY_COPIES = 4096;
    /** Maximum total placements across all copies. */
    public static final int MAX_ARRAY_PLACEMENTS = 1048576;

    public ArraySpec {
        Objects.requireNonNull(step, "step");
    }
}
