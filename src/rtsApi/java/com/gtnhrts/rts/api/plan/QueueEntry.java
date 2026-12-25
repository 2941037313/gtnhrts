package com.gtnhrts.rts.api.plan;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** C05 queue row; pins/tags are immutable defensive copies. */
public record QueueEntry(String entryId, String targetKey, String displayKey, int count, List<String> tags,
        boolean manualTree, Map<String, String> pins, int confirmedDone, QueueEntryState state, int orderIndex) {
    public QueueEntry {
        requireText(entryId, "entryId");
        requireText(targetKey, "targetKey");
        requireText(displayKey, "displayKey");
        if (count < 0 || confirmedDone < 0 || orderIndex < 0) {
            throw new IllegalArgumentException("count, confirmedDone and orderIndex must be >= 0");
        }
        tags = List.copyOf(Objects.requireNonNull(tags, "tags"));
        pins = Map.copyOf(Objects.requireNonNull(pins, "pins"));
        Objects.requireNonNull(state, "state");
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
