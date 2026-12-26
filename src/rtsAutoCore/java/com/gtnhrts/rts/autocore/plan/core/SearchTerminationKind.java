package com.gtnhrts.rts.autocore.plan.core;

/** Typed terminal classification for search outcome evidence, including truncation explicitly. */
public enum SearchTerminationKind {
    READY,
    EXHAUSTED,
    BUDGET_EXHAUSTED,
    CANCELLED,
    TRUNCATED,
    UNSUPPORTED,
    WAITING_FOR_SELECTION,
    INTERNAL_ERROR,
    UNSPECIFIED
}
