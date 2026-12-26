package com.gtnhrts.rts.autocore.plan.core;

/** Typed result of one real candidate-route attempt; never inferred from legacy display strings. */
public enum RouteAttemptOutcome {
    OK,
    MISSING,
    DISABLED,
    CYCLE,
    QUANTUM,
    NO_STATION,
    BATCH_REJECTED,
    STAGE_REJECTED,
    UPSTREAM_FAILURE,
    SHARED_PORT_CONFLICT,
    BUDGET_EXHAUSTED,
    CANCELLED,
    TRUNCATED,
    INTERNAL_ERROR
}
