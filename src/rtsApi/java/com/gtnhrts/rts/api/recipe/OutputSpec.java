package com.gtnhrts.rts.api.recipe;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Objects;

/** One item or fluid output with basis-point probability and role. */
public record OutputSpec(
        ItemKey item,
        FluidKey fluid,
        int count,
        int chanceBp,
        OutputRole role) {

    public OutputSpec {
        if ((item == null) == (fluid == null)) {
            throw new IllegalArgumentException("output must specify exactly one of item or fluid");
        }
        if (count <= 0) {
            throw new IllegalArgumentException("count must be > 0");
        }
        if (chanceBp < 0 || chanceBp > 10_000) {
            throw new IllegalArgumentException("chanceBp must be in [0, 10000]");
        }
        Objects.requireNonNull(role, "role");
    }

    public boolean guaranteed() {
        return chanceBp == 10_000;
    }
}
