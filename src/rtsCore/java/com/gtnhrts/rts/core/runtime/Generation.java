package com.gtnhrts.rts.core.runtime;

import java.util.Objects;

/** Immutable non-negative generation value; stale results are rejected by generation comparison. */
public record Generation(long value) {

    public Generation {
        if (value < 0) {
            throw new IllegalArgumentException("Generation value must be >= 0");
        }
    }

    public static Generation initial() {
        return new Generation(0L);
    }

    public static Generation of(long value) {
        return new Generation(value);
    }

    public Generation next() {
        if (value == Long.MAX_VALUE) {
            throw new IllegalStateException("Generation cannot advance beyond Long.MAX_VALUE");
        }
        return new Generation(value + 1L);
    }

    public boolean isNewerThan(Generation other) {
        Objects.requireNonNull(other, "other");
        return value > other.value;
    }

    public boolean matches(Generation other) {
        Objects.requireNonNull(other, "other");
        return value == other.value;
    }
}
