package com.gtnhrts.rts.api.world;

import java.util.Objects;

public record WorldPos(int dimension, BlockPos pos) {

    public WorldPos {
        Objects.requireNonNull(pos, "pos");
    }
}
