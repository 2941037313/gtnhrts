package com.gtnhrts.rts.architect.blueprint.library;

import java.util.Objects;

/** One immutable content version; current points at the version stored in the current content key. */
public record BlueprintVersion(int version, String createdAt, String sourceHash, String contentDigest,
        String origin, boolean current) {
    public BlueprintVersion {
        if (version < 1) throw new IllegalArgumentException("version must be >= 1");
        if (createdAt == null || createdAt.isBlank() || sourceHash == null || sourceHash.isBlank()
                || contentDigest == null || contentDigest.isBlank() || origin == null || origin.isBlank()) {
            throw new IllegalArgumentException("version fields required");
        }
    }
    public BlueprintVersion asCurrent(boolean value) {
        return new BlueprintVersion(version, createdAt, sourceHash, contentDigest, origin, value);
    }
}
