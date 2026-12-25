package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** Directed expected connection from one cell toward its 6-adjacent peer. */
public record WireGraphEdge(GridPos from, GridPos to, Face face, String networkId, boolean existing) {

    public WireGraphEdge {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(face, "face");
        if (networkId == null || networkId.isBlank()) {
            throw new IllegalArgumentException("networkId must be non-blank");
        }
        if (WireConnections.direction(from, to) != face) {
            throw new IllegalArgumentException("edge face must point from the adjacent from-cell to to-cell");
        }
    }
}
