package com.gtnhrts.rts.architect.blueprint.library;

import java.util.*;

/** Persisted root: index projection plus per-asset undo/redo histories. */
public record BlueprintLibrary(BlueprintLibraryIndex index, Map<String, EditHistory> histories) {
    public BlueprintLibrary {
        Objects.requireNonNull(index, "index");
        TreeMap<String, EditHistory> copy = new TreeMap<>();
        for (Map.Entry<String, EditHistory> e : Objects.requireNonNull(histories, "histories").entrySet()) {
            if (e.getKey() == null || e.getValue() == null) throw new IllegalArgumentException("null history entry");
            if (!e.getValue().empty()) copy.put(e.getKey(), e.getValue());
        }
        histories = Collections.unmodifiableMap(copy);
    }
    public static BlueprintLibrary empty() {
        return new BlueprintLibrary(BlueprintLibraryIndex.empty(), Map.of());
    }
    public EditHistory history(String assetId) {
        return histories.getOrDefault(assetId, EditHistory.none());
    }
}
