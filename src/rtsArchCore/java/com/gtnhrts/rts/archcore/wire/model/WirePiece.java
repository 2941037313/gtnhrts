package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Objects;

/** One physical piece: registry block id + metadata + exact P030 item identity. */
public record WirePiece(String blockId, int meta, ItemKey itemKey) {

    public WirePiece {
        if (blockId == null || blockId.trim().isEmpty() || blockId.length() > 256) {
            throw new IllegalArgumentException("blockId must be non-blank and at most 256 chars");
        }
        if (meta < 0 || meta > 32767) {
            throw new IllegalArgumentException("meta must be in [0, 32767]");
        }
        Objects.requireNonNull(itemKey, "itemKey");
    }
}
