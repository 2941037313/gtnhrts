package com.gtnhrts.rts.archcore.blueprint.diff;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** Stable world cell key ordered by dimension then x,y,z. */
public record CellKey(int dimension, GridPos pos) implements Comparable<CellKey> {
    public CellKey { Objects.requireNonNull(pos, "pos"); }
    @Override public int compareTo(CellKey o) {
        int c = Integer.compare(dimension, o.dimension); if (c != 0) return c;
        c = Integer.compare(pos.x(), o.pos.x()); if (c != 0) return c;
        c = Integer.compare(pos.y(), o.pos.y()); if (c != 0) return c;
        return Integer.compare(pos.z(), o.pos.z());
    }
}
