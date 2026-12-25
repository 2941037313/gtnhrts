package com.gtnhrts.rts.archcore.blueprint.transform;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** One copy x one source cell, including its transformed local and target world coordinates. */
public record ArrayPlacement(int copyIndex, int kx, int ky, int kz, GridPos sourceLocal, GridPos local, GridPos world) {
    public ArrayPlacement {
        Objects.requireNonNull(sourceLocal); Objects.requireNonNull(local); Objects.requireNonNull(world);
        if (copyIndex < 0 || kx < 0 || ky < 0 || kz < 0) throw new IllegalArgumentException("array indices");
    }
}
