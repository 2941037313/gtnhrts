package com.gtnhrts.rts.api.data;

import java.util.Objects;

/** Dataset key: scope + optional dimension path segment + kind + name. Validity is enforced by DataStore. */
public record DataKey(ScopeId scope, int dimension, String kind, String name) {

    public static final int NO_DIMENSION = Integer.MIN_VALUE;

    public DataKey {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(name, "name");
    }
}
