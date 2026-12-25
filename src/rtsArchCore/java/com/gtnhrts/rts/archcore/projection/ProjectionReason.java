package com.gtnhrts.rts.archcore.projection;

/** Frozen per-cell classification reason. */
public enum ProjectionReason {
    NONE,
    ACTIONABLE,
    ALREADY_MATCHED,
    KEEP,
    MISSING_MATERIAL,
    STOCK_UNKNOWN,
    CONFIG_MISMATCH,
    CONFIG_UNREADABLE,
    CHUNK_UNLOADED,
    PROTECTION_DENIED,
    PROTECTION_UNKNOWN,
    OCCUPIED,
    CONFLICT,
    TARGET_STALE,
    TARGET_OCCUPIED,
    VERIFY_MISMATCH,
    OUT_OF_RANGE,
    DIMENSION_MISMATCH,
    STALE_PLAN
}
