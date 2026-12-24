package com.gtnhrts.rts.api.nav;

import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Objects;

public record PathNode(WorldPos pos, MoveKind move, int ticks, double cost) {

    public PathNode {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(move, "move");
        if (ticks < 0) {
            throw new IllegalArgumentException("ticks must be >= 0");
        }
        if (!Double.isFinite(cost) || cost < 0) {
            throw new IllegalArgumentException("cost must be finite and >= 0");
        }
    }
}
