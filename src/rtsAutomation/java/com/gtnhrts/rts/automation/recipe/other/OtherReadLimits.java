package com.gtnhrts.rts.automation.recipe.other;

public record OtherReadLimits(int maxRecipesPerSource, int maxRecipesTotal, int maxIssues,
        int maxInputs, int maxAlternatives) {
    public OtherReadLimits {
        if (maxRecipesPerSource <= 0 || maxRecipesTotal <= 0 || maxIssues <= 0
                || maxInputs <= 0 || maxAlternatives <= 0) {
            throw new IllegalArgumentException("all other-recipe read limits must be > 0");
        }
    }
    public static OtherReadLimits standard() { return new OtherReadLimits(2_000, 20_000, 64, 16, 64); }
}
