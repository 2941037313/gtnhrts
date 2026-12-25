package com.gtnhrts.rts.autocore.plan.core;

/** P057 search outcome; P062/P064 map this to the public plan status. */
public enum SearchOutcome {
    READY,
    EXHAUSTED,
    BUDGET,
    CANCELLED,
    UNSUPPORTED,
    WAITING_FOR_SELECTION
}
