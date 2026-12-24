package com.gtnhrts.rts.core.migrate;

import com.gtnhrts.rts.api.migrate.ImportKind;
import com.gtnhrts.rts.api.migrate.Importer;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class ImportRegistry {
    private final Map<ImportKind, Importer> importers = new LinkedHashMap<>();
    private final Map<String, ImportKind> ids = new LinkedHashMap<>();
    /** Rejects duplicate kind or id without overwriting existing importer. */
    public boolean register(Importer importer) {
        if (importer == null || importer.kind() == null || importer.id() == null || importer.id().isBlank()) return false;
        if (importers.containsKey(importer.kind()) || ids.containsKey(importer.id())) return false;
        importers.put(importer.kind(), importer);
        ids.put(importer.id(), importer.kind());
        return true;
    }
    public Optional<Importer> find(ImportKind kind) { return Optional.ofNullable(importers.get(kind)); }
    public Collection<Importer> all() { return List.copyOf(importers.values()); }
}
