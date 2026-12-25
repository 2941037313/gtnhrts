package com.gtnhrts.rts.autocore.plan.budget;

/** Irreversible checkpoint outcome; only CONTINUE allows the search to proceed. */
public enum BudgetOutcome {
    CONTINUE,
    NODES_EXHAUSTED,
    DEPTH_EXHAUSTED,
    TIME_EXHAUSTED,
    STAGES_EXHAUSTED,
    CANDIDATES_EXHAUSTED,
    ALTERNATIVES_EXHAUSTED,
    CANCELLED
}
