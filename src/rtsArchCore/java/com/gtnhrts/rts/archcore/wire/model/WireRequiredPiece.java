package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Objects;

/** One required piece for a graph cell; attachFace may be null for symmetric cable/junction. */
public record WireRequiredPiece(GridPos pos, String blockId, int meta, ItemKey itemKey, Face attachFace,
        PieceKind kind) {

    public enum PieceKind {
        CABLE,
        CORNER,
        JUNCTION,
        ENDPOINT
    }

    public WireRequiredPiece {
        Objects.requireNonNull(pos, "pos");
        if (blockId == null || blockId.isBlank() || blockId.length() > 256) {
            throw new IllegalArgumentException("blockId must be non-blank and at most 256 chars");
        }
        if (meta < 0 || meta > 32767) {
            throw new IllegalArgumentException("meta must be in [0, 32767]");
        }
        Objects.requireNonNull(itemKey, "itemKey");
        Objects.requireNonNull(kind, "kind");
    }
}
