package com.gtnhrts.rts.autocore.recipe.model;

public record RecipeModelLimits(
        int maxRecipes,
        int maxInputs,
        int maxOutputs,
        int maxAlternatives,
        int maxIds,
        int maxStringChars) {
    public RecipeModelLimits {
        if (maxRecipes <= 0 || maxInputs <= 0 || maxOutputs <= 0 || maxAlternatives <= 0
                || maxIds <= 0 || maxStringChars <= 0) {
            throw new IllegalArgumentException("all recipe model limits must be > 0");
        }
    }
    public static RecipeModelLimits standard() { return new RecipeModelLimits(20_000, 16, 16, 64, 64, 128); }
}
