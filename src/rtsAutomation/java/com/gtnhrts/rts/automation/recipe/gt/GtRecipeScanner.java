package com.gtnhrts.rts.automation.recipe.gt;

@FunctionalInterface
public interface GtRecipeScanner {
    GtRecipeSnapshot scan(GtReadContext context);
}
