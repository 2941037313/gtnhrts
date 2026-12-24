package com.gtnhrts.rts.api.migrate;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public record ImportReport(String importId, long atMs, List<ImportSource> sources,
        Map<ImportKind, Integer> files, Map<ImportKind, Integer> records, Map<ImportKind, Integer> accepted,
        Map<ImportKind, Integer> skipped, Map<ImportKind, Integer> conflicts, Map<ImportKind, Integer> rejected,
        List<ImportConflict> conflictList, List<ImportDiagnostic> diagnostics, String dryRunDigest,
        boolean applyAllowed) {
    public ImportReport {
        Objects.requireNonNull(importId, "importId");
        Objects.requireNonNull(dryRunDigest, "dryRunDigest");
        if (atMs < 0) throw new IllegalArgumentException("negative atMs");
        sources = List.copyOf(Objects.requireNonNull(sources, "sources"));
        files = complete(files, "files");
        records = complete(records, "records");
        accepted = complete(accepted, "accepted");
        skipped = complete(skipped, "skipped");
        conflicts = complete(conflicts, "conflicts");
        rejected = complete(rejected, "rejected");
        conflictList = List.copyOf(Objects.requireNonNull(conflictList, "conflictList"));
        diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
    }
    private static Map<ImportKind, Integer> complete(Map<ImportKind, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        EnumMap<ImportKind, Integer> result = new EnumMap<>(ImportKind.class);
        for (ImportKind kind : ImportKind.values()) {
            Integer count = source.getOrDefault(kind, 0);
            if (count == null || count < 0) throw new IllegalArgumentException("negative count for " + kind);
            result.put(kind, count);
        }
        return Collections.unmodifiableMap(result);
    }
    public int rejectedTotal() {
        return rejected.values().stream().mapToInt(Integer::intValue).sum();
    }
}
