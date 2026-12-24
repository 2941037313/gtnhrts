package com.gtnhrts.rts.api.plan;

/** Bounded planning budget; zero is legal and means immediate exhaustion. */
public record PlanBudget(
        int maxDepth,
        int maxNodes,
        long maxMillis,
        int maxStages,
        int maxCandidatesPerNode,
        int maxAlternativesPerIngredient) {

    public PlanBudget {
        requireNonNegative(maxDepth, "maxDepth");
        requireNonNegative(maxNodes, "maxNodes");
        if (maxMillis < 0) {
            throw new IllegalArgumentException("maxMillis must be >= 0");
        }
        requireNonNegative(maxStages, "maxStages");
        requireNonNegative(maxCandidatesPerNode, "maxCandidatesPerNode");
        requireNonNegative(maxAlternativesPerIngredient, "maxAlternativesPerIngredient");
    }

    public static PlanBudget standard() {
        return new PlanBudget(48, 120_000, 6_000L, 2_048, 300, 64);
    }

    private static void requireNonNegative(int value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must be >= 0");
        }
    }
}
