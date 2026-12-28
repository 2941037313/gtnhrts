package com.gtnhrts.rts.architect.build.diag;

/** Diagnostic categories; codes retain their existing C06 meaning and are never newly invented. */
public enum BuildFindingKind {
    MISSING, MISMATCH, ORIENTATION, BLOCKED, PROTECTION, UNLOADED, DIMENSION_MISMATCH,
    MATERIAL_SHORTAGE, RETRY_EXHAUSTED, TARGET_STALE, UNVERIFIED, INTERRUPTED, PLAN_STALE
}
