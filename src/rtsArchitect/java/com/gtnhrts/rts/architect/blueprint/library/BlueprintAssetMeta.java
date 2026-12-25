package com.gtnhrts.rts.architect.blueprint.library;

import com.gtnhrts.rts.api.blueprint.BlueprintFormat;
import java.util.*;

/** Asset metadata only; never carries cells, inventories, players or world coordinates. */
public record BlueprintAssetMeta(String assetId, String name, String description, List<String> tags,
        BlueprintFormat format, String sourceName, String sourceHash, int cellCount, int missingCount,
        String createdAt, String updatedAt) {
    public static final String ID_PATTERN = "bp-[a-f0-9]{12}";
    public BlueprintAssetMeta {
        require(assetId, "assetId"); require(name, "name"); require(description, "description");
        require(format, "format"); require(sourceName, "sourceName"); require(sourceHash, "sourceHash");
        require(createdAt, "createdAt"); require(updatedAt, "updatedAt");
        if (!assetId.matches(ID_PATTERN)) throw new IllegalArgumentException("invalid assetId");
        tags = List.copyOf(Objects.requireNonNull(tags, "tags"));
        if (cellCount < 0 || missingCount < 0 || missingCount > cellCount) throw new IllegalArgumentException("invalid counts");
    }
    private static void require(Object value, String label) {
        if (value == null) throw new IllegalArgumentException(label + " required");
    }
    public BlueprintAssetMeta withUpdated(String newUpdatedAt) {
        return new BlueprintAssetMeta(assetId, name, description, tags, format, sourceName, sourceHash,
                cellCount, missingCount, createdAt, newUpdatedAt);
    }
}
