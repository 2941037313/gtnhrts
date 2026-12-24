package com.gtnhrts.rts.api.build;

/** Per-cell read-only projection state. It is derived for display and never mutates a plan. */
public enum ProjectionStatus {
    PLACEABLE,
    ALREADY_MATCHED,
    MISSING_MATERIAL,
    BLOCKED,
    CONFIG_MISMATCH,
    OUT_OF_RANGE
}
