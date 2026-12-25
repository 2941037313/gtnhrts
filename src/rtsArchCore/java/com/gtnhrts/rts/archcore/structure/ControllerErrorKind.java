package com.gtnhrts.rts.archcore.structure;

/** Classified controller readback error supplied by P085; raw text is never used for control flow. */
public enum ControllerErrorKind {
    NONE,
    STRUCTURE_MISSING,
    STRUCTURE_MISMATCH,
    MAINTENANCE,
    UNSUPPORTED,
    UNKNOWN
}
