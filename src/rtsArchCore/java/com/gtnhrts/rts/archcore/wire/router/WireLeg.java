package com.gtnhrts.rts.archcore.wire.router;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.List;
import java.util.Objects;

/** One routed leg between a source endpoint and a fixed destination/tree attach cell. */
public record WireLeg(GridPos from, GridPos to, List<GridPos> path, int bends, long cost) {
    public WireLeg {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        path = List.copyOf(Objects.requireNonNull(path, "path"));
        if (path.isEmpty() || !path.get(0).equals(from) || !path.get(path.size() - 1).equals(to)
                || bends < 0 || cost < 0) {
            throw new IllegalArgumentException("invalid routed leg");
        }
    }
}
