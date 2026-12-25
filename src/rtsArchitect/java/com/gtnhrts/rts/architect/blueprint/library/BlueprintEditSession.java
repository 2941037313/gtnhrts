package com.gtnhrts.rts.architect.blueprint.library;

import java.util.Objects;

/** Read-only session projection of one asset's persisted edit history. */
public record BlueprintEditSession(String assetId, EditHistory history) {
    public BlueprintEditSession {
        if (assetId == null || assetId.isBlank()) throw new IllegalArgumentException("assetId required");
        Objects.requireNonNull(history, "history");
    }
}
