package com.gtnhrts.rts.addons.crops.model;

import java.util.Objects;

/** Field execution priority in [0, 100]; smaller values sort first, never random. */
public record FieldPriority(int value) implements Comparable<FieldPriority> {

    public static final int MIN = 0;
    public static final int MAX = 100;
    public static final FieldPriority NORMAL = new FieldPriority(50);

    public FieldPriority {
        if (value < MIN || value > MAX) {
            throw new IllegalArgumentException("field priority must be in [" + MIN + ", " + MAX + "]");
        }
    }

    public static FieldPriority of(int value) {
        return new FieldPriority(value);
    }

    public static FieldPriority normal() {
        return NORMAL;
    }

    @Override
    public int compareTo(FieldPriority other) {
        return Integer.compare(value, Objects.requireNonNull(other, "other").value);
    }
}
