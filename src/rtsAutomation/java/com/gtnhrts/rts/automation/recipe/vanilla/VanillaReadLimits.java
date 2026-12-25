package com.gtnhrts.rts.automation.recipe.vanilla;

public record VanillaReadLimits(int maxRecipes, int maxIssues, int maxFuelCandidates) {
    public VanillaReadLimits {
        if (maxRecipes <= 0 || maxIssues <= 0 || maxFuelCandidates <= 0) {
            throw new IllegalArgumentException("all vanilla read limits must be > 0");
        }
    }
    public static VanillaReadLimits standard() { return new VanillaReadLimits(10_000, 64, 4_096); }
}
