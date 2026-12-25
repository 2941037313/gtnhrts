package com.gtnhrts.rts.automation.recipe.gt;

public record GtReadLimits(int maxMaps, int maxRecipesPerMap, int maxRecipesTotal,
        int maxIssues, int maxCircuitConfig, int maxSpecialAlternatives) {
    public GtReadLimits {
        if (maxMaps <= 0 || maxRecipesPerMap <= 0 || maxRecipesTotal <= 0 || maxIssues <= 0
                || maxCircuitConfig <= 0 || maxSpecialAlternatives <= 0) {
            throw new IllegalArgumentException("all GT read limits must be > 0");
        }
    }
    public static GtReadLimits standard() { return new GtReadLimits(256, 2_000, 20_000, 64, 24, 16); }
}
