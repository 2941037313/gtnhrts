package com.gtnhrts.rts.archcore.wire.model;

/** Outcome of attempting to continue an existing wire cell. */
public enum WireReuseDecision {
    REUSE,
    OCCUPIED,
    CROSS_NOT_CONNECTED,
    UNSUPPORTED,
    STALE
}
