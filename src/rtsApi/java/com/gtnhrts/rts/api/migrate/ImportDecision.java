package com.gtnhrts.rts.api.migrate;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

public record ImportDecision(String importId, ImportMode mode, Map<ImportKind, ImportKindPolicy> kinds,
        ConflictPolicy onConflict, String targetScope, String dryRunDigest, boolean confirm) {
    public ImportDecision {
        Objects.requireNonNull(importId, "importId");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(kinds, "kinds");
        Objects.requireNonNull(onConflict, "onConflict");
        if (importId.trim().isEmpty()) throw new IllegalArgumentException("importId must not be empty");
        EnumMap<ImportKind, ImportKindPolicy> normalized = new EnumMap<>(ImportKind.class);
        for (ImportKind kind : ImportKind.values()) {
            ImportKindPolicy policy = kinds.getOrDefault(kind, ImportKindPolicy.SKIP);
            if (policy == null) policy = ImportKindPolicy.SKIP;
            normalized.put(kind, policy);
        }
        for (Map.Entry<ImportKind, ImportKindPolicy> entry : kinds.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) throw new IllegalArgumentException("null kind policy");
        }
        kinds = Collections.unmodifiableMap(normalized);
    }
}
