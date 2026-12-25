package com.gtnhrts.rts.automation.recipe.gt;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public record GtRawSpecialSlot(List<ItemKey> alternatives) {
    public GtRawSpecialSlot {
        Objects.requireNonNull(alternatives, "alternatives");
        List<ItemKey> copy = new ArrayList<>();
        for (ItemKey key : alternatives) {
            if (key == null) throw new NullPointerException("special alternative");
            copy.add(key);
        }
        alternatives = List.copyOf(copy);
    }
}
