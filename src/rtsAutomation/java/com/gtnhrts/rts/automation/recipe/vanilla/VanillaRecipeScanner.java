package com.gtnhrts.rts.automation.recipe.vanilla;

@FunctionalInterface
public interface VanillaRecipeScanner {
    VanillaRecipeSnapshot scan(RecipeReadContext context);
}
