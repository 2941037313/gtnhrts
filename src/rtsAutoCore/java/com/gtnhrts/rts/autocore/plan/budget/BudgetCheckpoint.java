package com.gtnhrts.rts.autocore.plan.budget;

import java.util.Objects;

/** Immutable checkpoint evidence; proceed() is true only for CONTINUE. */
public record BudgetCheckpoint(BudgetOutcome outcome, long nodesVisited, int depth, int stages,
        long elapsedMillis, String nodeKey) {

    public BudgetCheckpoint {
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(nodeKey, "nodeKey");
        if (nodesVisited < 0 || depth < 0 || stages < 0 || elapsedMillis < 0) {
            throw new IllegalArgumentException("checkpoint counters must be >= 0");
        }
    }

    public boolean proceed() {
        return outcome == BudgetOutcome.CONTINUE;
    }
}
