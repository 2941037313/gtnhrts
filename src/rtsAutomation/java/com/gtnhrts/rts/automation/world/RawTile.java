package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.world.BlockPos;
import java.util.Objects;

/** Raw tile-entity observation; {@code typeId} is a stable implementation id, never a display name. */
public record RawTile(BlockPos pos, String blockId, String typeId, boolean inventoryLike) {

    public RawTile {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(blockId, "blockId");
        Objects.requireNonNull(typeId, "typeId");
        if (blockId.isEmpty() || typeId.isEmpty()) {
            throw new IllegalArgumentException("tile blockId and typeId must not be empty");
        }
    }
}
