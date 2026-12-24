package com.gtnhrts.rts.core.store;

import com.gtnhrts.rts.api.data.ScopeKind;
import java.util.Objects;
import java.util.Set;

public record KindSpec(
        String kind,
        Set<ScopeKind> scopes,
        boolean dimensioned,
        FailurePolicy policy,
        String ownerModule,
        boolean moduleNamespace,
        long maxBytes,
        int keepBackups) {

    public KindSpec {
        Objects.requireNonNull(kind, "kind");
        scopes = Set.copyOf(Objects.requireNonNull(scopes, "scopes"));
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(ownerModule, "ownerModule");
        if (maxBytes <= 0 || maxBytes > 32L * 1024L * 1024L) {
            throw new IllegalArgumentException("maxBytes must be in (0, 32 MiB]");
        }
        if (keepBackups < 0) {
            throw new IllegalArgumentException("keepBackups must be >= 0");
        }
    }
}
