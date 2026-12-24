package com.gtnhrts.rts.api.data;

import java.util.Objects;

/** Opaque canonical scope path segment/key generated only from ScopeId. */
public final class ScopeKey {

    private final String value;

    private ScopeKey(String value) {
        this.value = Objects.requireNonNull(value, "value");
    }

    public static ScopeKey of(ScopeId id) {
        Objects.requireNonNull(id, "id");
        return new ScopeKey(id.canonicalKey());
    }

    static ScopeKey trusted(String value) {
        return new ScopeKey(value);
    }

    public String value() {
        return value;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ScopeKey key && value.equals(key.value);
    }

    @Override
    public int hashCode() {
        return value.hashCode();
    }

    @Override
    public String toString() {
        return value;
    }
}
