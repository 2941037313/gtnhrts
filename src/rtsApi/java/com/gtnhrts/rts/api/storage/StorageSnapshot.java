package com.gtnhrts.rts.api.storage;

import java.util.List;
import java.util.Objects;

/**
 * Immutable observed storage facts. Empty entries + CONFIRMED means confirmed empty;
 * UNKNOWN means unknown, never zero; ESTIMATED is preview only.
 */
public record StorageSnapshot(
        StorageId id,
        long observedAt,
        long revision,
        Source source,
        Confidence confidence,
        List<StorageEntry> entries,
        List<String> diagnosticCodes) {

    public StorageSnapshot {
        Objects.requireNonNull(id, "id");
        if (observedAt < 0) {
            throw new IllegalArgumentException("observedAt must be >= 0");
        }
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(confidence, "confidence");
        entries = List.copyOf(Objects.requireNonNull(entries, "entries"));
        diagnosticCodes = List.copyOf(Objects.requireNonNull(diagnosticCodes, "diagnosticCodes"));
    }
}
