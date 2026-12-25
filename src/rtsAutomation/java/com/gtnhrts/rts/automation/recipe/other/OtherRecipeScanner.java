package com.gtnhrts.rts.automation.recipe.other;

@FunctionalInterface
public interface OtherRecipeScanner {
    OtherRecipeSnapshot scan(OtherReadContext context);
}
