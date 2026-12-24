package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.world.BlockPos;
import java.util.Objects;

/** Stable identity of a read-only observed tile entity; never exposes live MC objects or inventory content. */
public record TileEntityIdentity(BlockPos pos, String blockId, String typeId, boolean inventoryLike) {

    public TileEntityIdentity {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(blockId, "blockId");
        Objects.requireNonNull(typeId, "typeId");
        if (blockId.isEmpty() || typeId.isEmpty()) {
            throw new IllegalArgumentException("tile blockId and typeId must not be empty");
        }
    }
}
