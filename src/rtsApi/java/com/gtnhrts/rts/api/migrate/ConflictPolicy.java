package com.gtnhrts.rts.api.migrate;
/** Conflicts never overwrite; SKIP preserves target, KEEP_BOTH appends a numbered key. */
public enum ConflictPolicy { SKIP, KEEP_BOTH }
