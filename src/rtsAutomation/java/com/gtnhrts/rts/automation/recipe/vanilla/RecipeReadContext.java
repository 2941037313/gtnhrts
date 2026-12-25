package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.autocore.recipe.model.RecipeModelLimits;
import java.util.Objects;

public record RecipeReadContext(String catalogId, long revision, long tick,
        RecipeModelLimits modelLimits, VanillaReadLimits limits) {
    public RecipeReadContext {
        if (catalogId == null || catalogId.isBlank()) throw new IllegalArgumentException("catalogId required");
        if (revision < 0L || tick < 0L) throw new IllegalArgumentException("revision/tick must be >= 0");
        Objects.requireNonNull(modelLimits, "modelLimits");
        Objects.requireNonNull(limits, "limits");
    }
}
