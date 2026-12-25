package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Objects;

public record RawIc2Output(ItemKey item, int count, int chanceBp) {
    public RawIc2Output {
        Objects.requireNonNull(item, "item");
        if (count <= 0 || chanceBp < 0 || chanceBp > 10_000) {
            throw new IllegalArgumentException("invalid IC2 output");
        }
    }
}
