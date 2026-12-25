package com.gtnhrts.rts.autocore.storage.registry;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

public record CatalogPolicy(
        int scanRadius,
        int maxCandidates,
        int maxEntries,
        boolean includePlayerInventory,
        Set<StorageCategory> allowedCategories,
        UnknownStorageAccess unknownAccess,
        Set<String> denyProviderIds) {
    public CatalogPolicy {
        if (scanRadius < 0 || scanRadius > 16) throw new IllegalArgumentException("scanRadius must be in [0,16]");
        if (maxCandidates <= 0 || maxEntries <= 0 || maxEntries > maxCandidates) {
            throw new IllegalArgumentException("maxCandidates/maxEntries must be positive and maxEntries<=maxCandidates");
        }
        Objects.requireNonNull(allowedCategories, "allowedCategories");
        if (allowedCategories.isEmpty() || allowedCategories.contains(null)) {
            throw new IllegalArgumentException("allowedCategories must be non-empty without null");
        }
        allowedCategories = Collections.unmodifiableSet(EnumSet.copyOf(allowedCategories));
        Objects.requireNonNull(unknownAccess, "unknownAccess");
        Objects.requireNonNull(denyProviderIds, "denyProviderIds");
        Set<String> denied = new LinkedHashSet<>();
        for (String id : denyProviderIds) {
            if (id == null) throw new NullPointerException("denyProviderId");
            String normalized = id.toLowerCase(Locale.ROOT);
            if (!normalized.matches("[a-z0-9_.-]+")) throw new IllegalArgumentException("invalid denyProviderId");
            denied.add(normalized);
        }
        denyProviderIds = Collections.unmodifiableSet(denied);
    }

    public static CatalogPolicy standard() {
        return new CatalogPolicy(8, 512, 256, true, EnumSet.allOf(StorageCategory.class),
                UnknownStorageAccess.READ_ONLY, Set.of());
    }
}
