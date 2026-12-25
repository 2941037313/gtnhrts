package com.gtnhrts.rts.addons.research.thaum;

/**
 * Deterministic work bounds. There is no wall-clock budget in the pure solver: expansions is
 * its bounded "time" unit. Zero bounds are legal and normally yield a budget-exhausted plan.
 */
public record ResearchBudget(int maxExpansions, int maxDepth, int maxClicks, int maxPlacedCells) {
    public ResearchBudget {
        if (maxExpansions < 0 || maxDepth < 0 || maxClicks < 0 || maxPlacedCells < 0)
            throw new IllegalArgumentException("budget bounds must be >= 0");
    }

    public static ResearchBudget standard() { return new ResearchBudget(2000, 24, 24, 16); }
}
