package com.gtnhrts.rts.autocore.plan.probability;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Objects;

/** Confirmed tool durability; -1 means durability is unknown and contributes zero confirmed uses. */
public record ToolStock(ItemKey tool, int itemCount, int remainingUsesPerItem) {
    public ToolStock {
        Objects.requireNonNull(tool, "tool");
        if (itemCount < 0) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": itemCount must be >= 0");
        if (remainingUsesPerItem < -1)
            throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": remainingUsesPerItem must be >= -1");
    }
    public int confirmedUses() {
        if (remainingUsesPerItem < 0) return 0;
        long uses = (long) itemCount * remainingUsesPerItem;
        return uses > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) uses;
    }
}
