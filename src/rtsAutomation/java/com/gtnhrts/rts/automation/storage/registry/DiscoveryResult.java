package com.gtnhrts.rts.automation.storage.registry;

import com.gtnhrts.rts.autocore.storage.registry.StorageCatalog;
import java.util.List;
import java.util.Objects;

public record DiscoveryResult(StorageCatalog catalog, List<String> diagnostics) {
    public DiscoveryResult {
        Objects.requireNonNull(catalog, "catalog");
        diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
    }
}
