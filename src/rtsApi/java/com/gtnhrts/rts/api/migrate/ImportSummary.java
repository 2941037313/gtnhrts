package com.gtnhrts.rts.api.migrate;

import java.util.List;
import java.util.Objects;

public record ImportSummary(ImportKind kind, int records, int accepted, int skipped, int rejected,
        List<ImportConflict> conflicts, List<ImportDiagnostic> diagnostics) {
    public ImportSummary {
        Objects.requireNonNull(kind, "kind");
        conflicts = List.copyOf(Objects.requireNonNull(conflicts, "conflicts"));
        diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
        if (records < 0 || accepted < 0 || skipped < 0 || rejected < 0
                || accepted + skipped + rejected > records) {
            throw new IllegalArgumentException("invalid import summary counts");
        }
    }
}
