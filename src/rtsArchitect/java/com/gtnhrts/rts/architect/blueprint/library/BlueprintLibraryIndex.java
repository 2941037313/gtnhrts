package com.gtnhrts.rts.architect.blueprint.library;

import java.util.*;

/** Index projection persisted inside BlueprintLibrary at blueprint-index/index. */
public record BlueprintLibraryIndex(long libraryRevision, Map<String, BlueprintAsset> assets,
        Set<String> orphanAssets) {
    public BlueprintLibraryIndex {
        if (libraryRevision < 0) throw new IllegalArgumentException("libraryRevision must be >= 0");
        Map<String, BlueprintAsset> copy = new LinkedHashMap<>();
        for (Map.Entry<String, BlueprintAsset> e : Objects.requireNonNull(assets, "assets").entrySet()) {
            if (e.getKey() == null || e.getValue() == null || !e.getKey().equals(e.getValue().meta().assetId()))
                throw new IllegalArgumentException("asset map key mismatch");
            copy.put(e.getKey(), e.getValue());
        }
        TreeSet<String> orphans = new TreeSet<>();
        for (String orphan : Objects.requireNonNull(orphanAssets, "orphanAssets")) {
            if (orphan == null || orphan.isBlank()) throw new IllegalArgumentException("blank orphan");
            orphans.add(orphan);
        }
        assets = Collections.unmodifiableMap(new TreeMap<>(copy));
        orphanAssets = Collections.unmodifiableSet(orphans);
    }
    public static BlueprintLibraryIndex empty() {
        return new BlueprintLibraryIndex(0L, Map.of(), Set.of());
    }
}
