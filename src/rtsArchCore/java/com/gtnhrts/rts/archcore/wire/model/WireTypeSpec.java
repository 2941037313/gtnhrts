package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.wire.WiringFamily;
import java.util.Objects;
import java.util.Optional;

/** Version-neutral wire type declaration; real cable ids/blocks are supplied by P098. */
public record WireTypeSpec(
        WiringFamily family,
        String cableId,
        String blockId,
        int meta,
        ItemKey itemKey,
        Optional<WirePiece> cornerPiece,
        Optional<WirePiece> junctionPiece,
        Optional<WirePiece> endpointPiece,
        boolean junctionConnects,
        int maxConnections) {

    public WireTypeSpec {
        Objects.requireNonNull(family, "family");
        requireText(cableId, "cableId", 128);
        requireText(blockId, "blockId", 256);
        if (meta < 0 || meta > 32767) {
            throw new IllegalArgumentException("meta must be in [0, 32767]");
        }
        Objects.requireNonNull(itemKey, "itemKey");
        cornerPiece = Objects.requireNonNull(cornerPiece, "cornerPiece");
        junctionPiece = Objects.requireNonNull(junctionPiece, "junctionPiece");
        endpointPiece = Objects.requireNonNull(endpointPiece, "endpointPiece");
        if (maxConnections < 1 || maxConnections > 6) {
            throw new IllegalArgumentException("maxConnections must be in [1, 6]");
        }
    }

    public WireTypeSpec withMaxConnections(int maximum) {
        return new WireTypeSpec(family, cableId, blockId, meta, itemKey, cornerPiece, junctionPiece,
                endpointPiece, junctionConnects, maximum);
    }

    private static void requireText(String value, String field, int max) {
        if (value == null || value.trim().isEmpty() || value.length() > max) {
            throw new IllegalArgumentException(field + " must be non-blank and at most " + max + " chars");
        }
    }
}
