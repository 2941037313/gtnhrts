package com.gtnhrts.rts.automation.recipe.gt;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Objects;

public record GtRawItemStack(ItemKey item, int stackSize) {
    public GtRawItemStack { Objects.requireNonNull(item, "item"); }
}
