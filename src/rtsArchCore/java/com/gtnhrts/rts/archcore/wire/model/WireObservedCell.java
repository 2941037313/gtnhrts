package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** One read-only observed cell; a blank/null cableId means there is no wire of interest here. */
public record WireObservedCell(GridPos pos, String blockId, int meta, String cableId, int connectionMask,
        boolean junction, boolean loaded) {

    public WireObservedCell {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(blockId, "blockId");
        if (meta < 0 || meta > 32767) {
            throw new IllegalArgumentException("meta must be in [0, 32767]");
        }
        if (cableId != null && cableId.isBlank()) {
            cableId = null;
        }
        WireConnections.requireMask(connectionMask);
        if (loaded && blockId.isBlank()) {
            throw new IllegalArgumentException("loaded observed cell needs a blockId");
        }
    }

    public boolean isWire() {
        return loaded && cableId != null;
    }
}
