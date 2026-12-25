package com.gtnhrts.rts.addons.crops.model;

/**
 * Frozen 7x7 field grid. Local coordinates are {@code x,z in [0,6]}; every cell shares the field
 * origin's y and dimension. The shape does not assume that a water cell sits in the centre.
 */
public final class FieldShape {

    public static final int SIDE = 7;
    public static final int MIN_LOCAL = 0;
    public static final int MAX_LOCAL = SIDE - 1;
    public static final int CELL_COUNT = SIDE * SIDE;
    public static final int MAX_FIELDS_PER_SET = 64;

    private FieldShape() {
    }

    public static boolean inBounds(int localX, int localZ) {
        return localX >= MIN_LOCAL && localX <= MAX_LOCAL && localZ >= MIN_LOCAL && localZ <= MAX_LOCAL;
    }

    public static int index(int localX, int localZ) {
        if (!inBounds(localX, localZ)) {
            throw new IllegalArgumentException("local coordinates are outside the 7x7 field");
        }
        return localZ * SIDE + localX;
    }

    public static int localX(int index) {
        if (index < 0 || index >= CELL_COUNT) {
            throw new IllegalArgumentException("cell index must be in [0, 48]");
        }
        return index % SIDE;
    }

    public static int localZ(int index) {
        if (index < 0 || index >= CELL_COUNT) {
            throw new IllegalArgumentException("cell index must be in [0, 48]");
        }
        return index / SIDE;
    }
}
