package com.gtnhrts.rts.api.blueprint;

import java.util.Objects;

/** Blueprint-local pivot point relative to the minimum corner {@code A} (local origin 0,0,0). */
public record Pivot(GridPos local) {

    public Pivot {
        Objects.requireNonNull(local, "local");
    }
}
