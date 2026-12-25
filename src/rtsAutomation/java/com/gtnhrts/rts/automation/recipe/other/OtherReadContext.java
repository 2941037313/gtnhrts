package com.gtnhrts.rts.automation.recipe.other;

import com.gtnhrts.rts.autocore.recipe.model.RecipeModelLimits;

public record OtherReadContext(String catalogId, long revision, long tick,
        RecipeModelLimits modelLimits, OtherReadLimits limits) {
    public OtherReadContext {
        if (catalogId == null || catalogId.isBlank()) throw new IllegalArgumentException("catalogId required");
        if (revision < 0L || tick < 0L) throw new IllegalArgumentException("revision/tick must be >= 0");
        if (modelLimits == null) throw new IllegalArgumentException("modelLimits must not be null");
        if (limits == null) throw new IllegalArgumentException("limits must not be null");
    }
}
