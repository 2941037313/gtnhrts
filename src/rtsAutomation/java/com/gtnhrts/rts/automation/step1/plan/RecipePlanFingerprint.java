package com.gtnhrts.rts.automation.step1.plan;

import java.util.Objects;

/**
 * Content fingerprint of the facts a preview was computed from. {@link #mismatch} names the first
 * changed component so an order can be rejected as stale (RTS-PLAN-018) with a concrete reason
 * instead of silently re-planning and ordering.
 *
 * <p>Stock is compared by an exact canonical-map digest (item id + meta + normalized NBT, amounts)
 * plus the known flag; catalog by index revision and the selected recipe's content digest; world by
 * world key, generation, world revision and the observed station/storage catalog digest.
 */
public record RecipePlanFingerprint(
        String worldKey,
        long generation,
        long worldRevision,
        boolean stockKnown,
        String stockDigest,
        long catalogRevision,
        String catalogDigest,
        String stationDigest,
        String storageDigest) {

    public RecipePlanFingerprint {
        worldKey = worldKey == null ? "" : worldKey;
        stockDigest = nonNull(stockDigest);
        catalogDigest = nonNull(catalogDigest);
        stationDigest = nonNull(stationDigest);
        storageDigest = nonNull(storageDigest);
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }

    /** Returns the first changed component name, or empty when all compared facts still match. */
    public String mismatch(RecipePlanFingerprint current) {
        Objects.requireNonNull(current, "current");
        if (!worldKey.equals(current.worldKey)) return "worldKey";
        if (generation != current.generation) return "generation";
        if (worldRevision != current.worldRevision) return "worldRevision";
        if (stockKnown != current.stockKnown) return "stockKnown";
        if (!stockDigest.equals(current.stockDigest)) return "stock";
        if (catalogRevision != current.catalogRevision) return "catalogRevision";
        if (!catalogDigest.equals(current.catalogDigest)) return "catalog";
        if (!stationDigest.equals(current.stationDigest)) return "stations";
        if (!storageDigest.equals(current.storageDigest)) return "storage";
        return "";
    }

    public boolean matches(RecipePlanFingerprint current) {
        return mismatch(current).isEmpty();
    }
}
