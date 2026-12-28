package com.gtnhrts.rts.ui.page.storage;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Neutral read-only catalog projection; never calls P031 discovery or storage ports. */
public final class StorageCatalogView {
    public enum Availability { AVAILABLE, UNAVAILABLE, UNKNOWN, MISSING_MOD }

    public record Entry(String key, String source, String scope, Availability availability, String confidence,
            boolean readOnly, String reasonKey) {
        public Entry {
            if (key == null || key.isBlank() || source == null || source.isBlank() || scope == null || scope.isBlank())
                throw new IllegalArgumentException("catalog entry identity required");
            Objects.requireNonNull(availability, "availability");
            confidence = confidence == null || confidence.isBlank() ? "UNKNOWN" : confidence;
            reasonKey = reasonKey == null ? "" : reasonKey;
        }
    }

    public record Snapshot(String revision, List<Entry> entries, boolean available, String reasonKey) {
        public Snapshot {
            Objects.requireNonNull(revision, "revision");
            entries = List.copyOf(Objects.requireNonNull(entries, "entries"));
            for (Entry entry : entries) Objects.requireNonNull(entry, "entry");
            reasonKey = reasonKey == null ? "" : reasonKey;
        }
    }

    @FunctionalInterface
    public interface Source { Snapshot read(); }

    private final Source source;
    private Snapshot snapshot = new Snapshot("", List.of(), true, "");
    private boolean unavailable;
    private boolean stale;

    public StorageCatalogView(Source source) { this.source = Objects.requireNonNull(source, "source"); }

    public Snapshot refresh() {
        Snapshot next;
        try { next = source.read(); } catch (RuntimeException failure) { next = null; }
        if (next == null) {
            unavailable = true;
            stale = !snapshot.entries().isEmpty();
            return snapshot;
        }
        snapshot = next;
        unavailable = !next.available();
        stale = false;
        return snapshot;
    }

    public Snapshot snapshot() { return snapshot; }
    public String revision() { return snapshot.revision(); }
    public boolean unavailable() { return unavailable; }
    public boolean stale() { return stale; }
    public List<Entry> entries() { return snapshot.entries(); }
    public Entry find(String key) {
        for (Entry entry : snapshot.entries()) if (entry.key().equals(key)) return entry;
        return null;
    }

    public List<Entry> visible(StorageViewState state) {
        if (unavailable) return List.of();
        List<Entry> rows = new ArrayList<>();
        String sourceFilter = state == null ? "" : state.filter(StorageViewState.FILTER_SOURCE);
        String availabilityFilter = state == null ? "" : state.filter(StorageViewState.FILTER_AVAILABILITY);
        String confidenceFilter = state == null ? "" : state.filter(StorageViewState.FILTER_CONFIDENCE);
        String query = state == null ? "" : state.filter(StorageViewState.FILTER_QUERY).toLowerCase(java.util.Locale.ROOT);
        for (Entry entry : snapshot.entries()) {
            if (!sourceFilter.isEmpty() && !sourceFilter.equals(entry.source())) continue;
            if (!availabilityFilter.isEmpty() && !availabilityFilter.equals(entry.availability().name())) continue;
            if (!confidenceFilter.isEmpty() && !confidenceFilter.equals(entry.confidence())) continue;
            if (!query.isEmpty() && !(entry.key() + " " + entry.source() + " " + entry.scope())
                    .toLowerCase(java.util.Locale.ROOT).contains(query)) continue;
            rows.add(entry);
        }
        return List.copyOf(rows);
    }

    public void retainSelection(StorageViewState state) {
        if (state == null) return;
        String selected = state.selectedCatalogKey();
        if (!selected.isEmpty() && visible(state).stream().noneMatch(e -> e.key().equals(selected)))
            state.select(StorageViewState.SELECT_CATALOG, "", Math.max(0L, state.lastTick()));
    }

    public String placeholderKey() {
        if (unavailable) return snapshot.reasonKey().isBlank() ? "rts.ui.storage.catalog.unavailable" : snapshot.reasonKey();
        return snapshot.entries().isEmpty() ? "rts.ui.storage.catalog.empty" : "";
    }

    public static String availabilityKey(Entry entry) {
        return switch (entry.availability()) {
            case AVAILABLE -> "";
            case UNKNOWN -> "rts.ui.storage.catalog.unknown";
            case UNAVAILABLE, MISSING_MOD -> "rts.ui.storage.catalog.unavailable";
        };
    }
}
