package com.gtnhrts.rts.autocore.search;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Deterministic pure index construction/incremental replacement. A failing kind is skipped with
 * a diagnostic; whole-source failure propagates to the runtime which retains the last good index.
 */
public final class SearchIndexBuilder {
    public static final int MAX_ENTRIES = 100_000;
    public static final List<String> KINDS = List.of("item", "fluid", "machine", "recipe", "page", "blueprint");

    private SearchIndexBuilder() {
    }

    public static SearchIndex build(long revision, SearchIndexSource source) {
        return build(revision, source, PinyinInitialProvider.EMPTY);
    }

    public static SearchIndex build(long revision, SearchIndexSource source, PinyinInitialProvider pinyin) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(pinyin, "pinyin");
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        LinkedHashMap<String, Merged> merged = new LinkedHashMap<>();
        List<SearchDiagnostic> diagnostics = new ArrayList<>();
        for (String kind : KINDS) {
            collect(kind, source, merged, diagnostics);
        }
        return finish(revision, merged, diagnostics, pinyin);
    }

    /** Replaces only changedKinds from source and reuses previous entries of other kinds. */
    public static SearchIndex incremental(SearchIndex previous, long revision, SearchIndexSource source,
            Set<String> changedKinds, PinyinInitialProvider pinyin) {
        Objects.requireNonNull(previous, "previous");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(pinyin, "pinyin");
        if (revision <= previous.revision()) {
            throw new IllegalArgumentException("revision must increase");
        }
        if (changedKinds == null || changedKinds.isEmpty() || !KINDS.containsAll(changedKinds)) {
            throw new IllegalArgumentException("changedKinds must be a non-empty subset of kinds");
        }
        if (previous.status() != SearchIndexStatus.READY) {
            return build(revision, source, pinyin);
        }
        LinkedHashMap<String, Merged> merged = new LinkedHashMap<>();
        for (SearchIndex.Entry entry : previous.entries) {
            if (!changedKinds.contains(entry.kind)) {
                merged.put(entry.kind + '\0' + entry.key, Merged.fromEntry(entry));
            }
        }
        List<SearchDiagnostic> diagnostics = new ArrayList<>();
        for (String kind : KINDS) {
            if (changedKinds.contains(kind)) {
                collect(kind, source, merged, diagnostics);
            }
        }
        return finish(revision, merged, diagnostics, pinyin);
    }

    private static void collect(String kind, SearchIndexSource source, Map<String, Merged> merged,
            List<SearchDiagnostic> diagnostics) {
        List<SearchRecord> records;
        try {
            records = switch (kind) {
                case "item" -> source.items();
                case "fluid" -> source.fluids();
                case "machine" -> source.machines();
                case "recipe" -> source.recipes();
                case "page" -> source.pages();
                case "blueprint" -> source.blueprints();
                default -> List.of();
            };
        } catch (RuntimeException skipped) {
            addDiagnostic(diagnostics, new SearchDiagnostic(SearchDiagnostic.CODE_SOURCE_SKIPPED,
                    SearchDiagnostic.KEY_SOURCE_SKIPPED, "source:" + kind));
            return;
        }
        if (records == null) {
            addDiagnostic(diagnostics, new SearchDiagnostic(SearchDiagnostic.CODE_SOURCE_SKIPPED,
                    SearchDiagnostic.KEY_SOURCE_SKIPPED, "source:" + kind));
            return;
        }
        for (SearchRecord record : records) {
            if (record == null || !kind.equals(record.kind())) {
                addDiagnostic(diagnostics, new SearchDiagnostic(SearchDiagnostic.CODE_SOURCE_SKIPPED,
                        SearchDiagnostic.KEY_SOURCE_SKIPPED, "record:" + kind));
                continue;
            }
            String id = kind + '\0' + record.key();
            Merged target = merged.get(id);
            if (target == null) {
                target = new Merged(record.kind(), record.key(), record.modId(), record.iconKey(),
                        record.badgeKey());
                merged.put(id, target);
            }
            target.names.addAll(record.names());
            if (target.iconKey.isEmpty()) {
                target.iconKey = record.iconKey();
            }
            if (target.badgeKey.isEmpty()) {
                target.badgeKey = record.badgeKey();
            }
            if (merged.size() > MAX_ENTRIES) {
                throw new IllegalStateException("search index exceeds maximum entries");
            }
        }
    }

    private static SearchIndex finish(long revision, Map<String, Merged> merged,
            List<SearchDiagnostic> diagnostics, PinyinInitialProvider pinyin) {
        List<SearchIndex.Entry> entries = new ArrayList<>(merged.size());
        boolean[] pinyinFailed = new boolean[1];
        for (Merged value : merged.values()) {
            entries.add(new SearchIndex.Entry(value.kind, value.key, value.modId, value.iconKey, value.badgeKey,
                    List.copyOf(value.names), pinyin, pinyinFailed));
        }
        if (pinyinFailed[0]) {
            addDiagnostic(diagnostics, new SearchDiagnostic(SearchDiagnostic.CODE_PINYIN_UNAVAILABLE,
                    SearchDiagnostic.KEY_PINYIN_UNAVAILABLE, "pinyin-provider-failed"));
        }
        entries.sort(java.util.Comparator.comparing((SearchIndex.Entry entry) -> entry.kind)
                .thenComparing(entry -> entry.key));
        return new SearchIndex(revision, SearchIndexStatus.READY, entries, diagnostics);
    }

    private static void addDiagnostic(List<SearchDiagnostic> diagnostics, SearchDiagnostic diagnostic) {
        if (diagnostics.size() < 64 && !diagnostics.contains(diagnostic)) {
            diagnostics.add(diagnostic);
        }
    }

    private static final class Merged {
        final String kind;
        final String key;
        final String modId;
        String iconKey;
        String badgeKey;
        final LinkedHashSet<String> names = new LinkedHashSet<>();

        Merged(String kind, String key, String modId, String iconKey, String badgeKey) {
            this.kind = kind;
            this.key = key;
            this.modId = modId;
            this.iconKey = iconKey;
            this.badgeKey = badgeKey;
            names.add(key);
        }

        static Merged fromEntry(SearchIndex.Entry entry) {
            Merged merged = new Merged(entry.kind, entry.key, entry.modId, entry.iconKey, entry.badgeKey);
            merged.names.clear();
            merged.names.addAll(entry.displayNames);
            return merged;
        }
    }
}
