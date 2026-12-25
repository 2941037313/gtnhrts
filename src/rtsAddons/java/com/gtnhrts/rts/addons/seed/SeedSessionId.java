package com.gtnhrts.rts.addons.seed;

import java.util.Objects;
import java.util.UUID;

/** Random, opaque in-memory session identifier; it is never derived from the seed value. */
public final class SeedSessionId {

    private final String value;

    private SeedSessionId(String value) {
        this.value = value;
    }

    /** Creates a fresh random UUID-based identifier. */
    public static SeedSessionId random() {
        return new SeedSessionId(UUID.randomUUID().toString());
    }

    public String value() {
        return value;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof SeedSessionId id && value.equals(id.value);
    }

    @Override
    public int hashCode() {
        return value.hashCode();
    }

    @Override
    public String toString() {
        return value;
    }

    /** Rejects arbitrary text where only a generated UUID-shaped id is expected. */
    static boolean looksLikeId(Object candidate) {
        return candidate instanceof SeedSessionId id && id.value.length() == 36
                && id.value.chars().allMatch(ch -> (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f')
                || ch == '-');
    }

    static SeedSessionId trusted(String value) {
        Objects.requireNonNull(value, "value");
        return new SeedSessionId(value);
    }
}
