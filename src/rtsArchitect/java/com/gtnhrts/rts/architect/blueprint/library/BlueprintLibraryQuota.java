package com.gtnhrts.rts.architect.blueprint.library;

/** Pure quota calculation helper; deleted assets are excluded from active usage. */
public final class BlueprintLibraryQuota {
    private BlueprintLibraryQuota() { }
    public record Usage(int activeAssets, long activeContentBytes, long indexBytes, long totalBytes) {
        public Usage {
            if (activeAssets < 0 || activeContentBytes < 0 || indexBytes < 0 || totalBytes < 0)
                throw new IllegalArgumentException("usage must be non-negative");
        }
    }
    public static Usage usage(BlueprintLibraryIndex index, long activeContentBytes, long indexBytes) {
        int active = 0;
        for (BlueprintAsset asset : index.assets().values()) if (!asset.deleted()) active++;
        long total = Math.addExact(Math.addExact(activeContentBytes, indexBytes), 0L);
        return new Usage(active, activeContentBytes, indexBytes, total);
    }
    public static boolean within(Usage usage) {
        return usage.activeAssets() <= BlueprintLibraryLimits.MAX_ASSETS
                && usage.indexBytes() <= BlueprintLibraryLimits.MAX_INDEX_BYTES
                && usage.totalBytes() <= BlueprintLibraryLimits.MAX_TOTAL_BYTES;
    }
    public static String summary(Usage usage) {
        return "assets=" + usage.activeAssets() + "/" + BlueprintLibraryLimits.MAX_ASSETS
                + ",totalBytes=" + usage.totalBytes() + "/" + BlueprintLibraryLimits.MAX_TOTAL_BYTES
                + ",indexBytes=" + usage.indexBytes() + "/" + BlueprintLibraryLimits.MAX_INDEX_BYTES;
    }
}
