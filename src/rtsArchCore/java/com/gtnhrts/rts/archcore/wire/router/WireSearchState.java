package com.gtnhrts.rts.archcore.wire.router;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** One labeled A* state: position, incoming travel face, bends, accumulated g and cell steps. */
public record WireSearchState(GridPos pos, Face incoming, int bends, long cost, int steps) {
    public WireSearchState {
        Objects.requireNonNull(pos, "pos");
        if (bends < 0 || cost < 0 || steps < 1) {
            throw new IllegalArgumentException("invalid search state counters");
        }
    }
}
