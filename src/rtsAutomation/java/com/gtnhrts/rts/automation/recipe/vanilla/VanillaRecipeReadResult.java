package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import java.util.Objects;

public record VanillaRecipeReadResult(RecipeCatalog catalog, CraftingGridLayoutIndex layouts) {
    public VanillaRecipeReadResult {
        Objects.requireNonNull(catalog, "catalog");
        Objects.requireNonNull(layouts, "layouts");
    }
}
