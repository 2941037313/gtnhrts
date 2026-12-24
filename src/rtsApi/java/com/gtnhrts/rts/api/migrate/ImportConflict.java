package com.gtnhrts.rts.api.migrate;

import java.util.List;
import java.util.Objects;

public record ImportConflict(ImportKind kind, String sourceKey, String targetKey, String reason,
        List<String> options) {
    public ImportConflict {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(sourceKey, "sourceKey");
        Objects.requireNonNull(targetKey, "targetKey");
        Objects.requireNonNull(reason, "reason");
        options = List.copyOf(Objects.requireNonNull(options, "options"));
    }
}
