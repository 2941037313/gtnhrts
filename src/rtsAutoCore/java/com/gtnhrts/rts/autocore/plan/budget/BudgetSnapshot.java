package com.gtnhrts.rts.autocore.plan.budget;

import java.util.Objects;

/** Read-only deterministic budget counters; elapsedMillis is evidence only, never ordering input. */
public record BudgetSnapshot(long nodesVisited, int nodesLimit, int depthReached, int depthLimit,
        int stagesBuilt, int stagesLimit, long elapsedMillis, long millisLimit, int candidates,
        int alternatives, BudgetOutcome outcome) {

    public BudgetSnapshot {
        Objects.requireNonNull(outcome, "outcome");
        if (nodesVisited < 0 || nodesLimit < 0 || depthReached < 0 || depthLimit < 0 || stagesBuilt < 0
                || stagesLimit < 0 || elapsedMillis < 0 || millisLimit < 0 || candidates < 0 || alternatives < 0) {
            throw new IllegalArgumentException("budget snapshot counters must be >= 0");
        }
    }
}
