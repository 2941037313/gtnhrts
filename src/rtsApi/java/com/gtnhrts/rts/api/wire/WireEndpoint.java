package com.gtnhrts.rts.api.wire;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/**
 * Explicit wire endpoint: position, attached face, family and exact cable id. Endpoints are never
 * guessed from the adjacent block type.
 */
public record WireEndpoint(GridPos pos, Face side, WiringFamily family, String cableId) {

    public WireEndpoint {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(family, "family");
        Objects.requireNonNull(cableId, "cableId");
    }
}
