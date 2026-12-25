package com.gtnhrts.rts.architect.blueprint.library;

import java.util.*;

/** Read-only projection for P110/P112/P143/P093 consumers; no mutable storage handles. */
public record BlueprintLibraryView(long libraryRevision, List<AssetView> assets, Set<String> orphanAssets,
        boolean quarantined, String quarantineCode, String quarantineMessageKey) {
    public record AssetView(BlueprintAssetMeta meta, int currentVersion, List<BlueprintVersion> versions,
            boolean deleted, boolean unreadable, long contentBytes, long totalBytes) {
        public AssetView {
            Objects.requireNonNull(meta, "meta");
            versions = List.copyOf(Objects.requireNonNull(versions, "versions"));
            if (contentBytes < 0 || totalBytes < 0) throw new IllegalArgumentException("negative bytes");
        }
        public boolean active() { return !deleted; }
    }
    public BlueprintLibraryView {
        assets = List.copyOf(Objects.requireNonNull(assets, "assets"));
        TreeSet<String> sorted = new TreeSet<>(Objects.requireNonNull(orphanAssets, "orphanAssets"));
        orphanAssets = Collections.unmodifiableSet(sorted);
        quarantineCode = quarantineCode == null ? "" : quarantineCode;
        quarantineMessageKey = quarantineMessageKey == null ? "" : quarantineMessageKey;
    }
    public List<AssetView> activeAssets() { return assets.stream().filter(AssetView::active).toList(); }
    public Optional<AssetView> find(String assetId) { return assets.stream().filter(a -> a.meta().assetId().equals(assetId)).findFirst(); }
}
