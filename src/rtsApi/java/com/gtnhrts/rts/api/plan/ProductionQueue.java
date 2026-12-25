package com.gtnhrts.rts.api.plan;

import com.gtnhrts.rts.api.data.ScopeId;
import java.util.List;
import java.util.Objects;

/** C05 production queue snapshot. */
public record ProductionQueue(String queueId, ScopeId scope, String selectedEntryId, List<QueueEntry> entries,
        boolean running, boolean paused, long revision) {
    public ProductionQueue {
        requireText(queueId, "queueId");
        Objects.requireNonNull(scope, "scope");
        if (selectedEntryId != null && selectedEntryId.isBlank()) {
            throw new IllegalArgumentException("selectedEntryId must be null or non-blank");
        }
        entries = List.copyOf(Objects.requireNonNull(entries, "entries"));
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
