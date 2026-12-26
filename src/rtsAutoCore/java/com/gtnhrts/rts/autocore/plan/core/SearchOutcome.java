package com.gtnhrts.rts.autocore.plan.core;

/** P057 search outcome; P062/P064 map this to the public plan status. */
public enum SearchOutcome {
    READY,
    EXHAUSTED,
    BUDGET,
    CANCELLED,
    /** Search stopped with an incomplete deterministic frontier; never a shortage proof. */
    TRUNCATED,
    UNSUPPORTED,
    WAITING_FOR_SELECTION
}
