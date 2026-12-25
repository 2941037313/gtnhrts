package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Objects;

public record RawFurnaceEntry(ItemKey input, ItemKey output, int outputCount) {
    public RawFurnaceEntry {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(output, "output");
        if (outputCount <= 0) throw new IllegalArgumentException("outputCount must be > 0");
    }
}
