package com.gtnhrts.rts.autocore.production.dispatch;

/** Bounded deterministic dispatch work; exceeding it is BUDGET, never "no candidate". */
public record DispatchBudget(int maxCandidates, int maxPortCombinations, int maxAssignments) {
    public DispatchBudget {
        if (maxCandidates <= 0 || maxPortCombinations <= 0 || maxAssignments <= 0) {
            throw new IllegalArgumentException("dispatch budgets must be > 0");
        }
    }

    public static DispatchBudget standard() {
        return new DispatchBudget(64, 64, 32);
    }
}
