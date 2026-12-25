package com.gtnhrts.rts.archcore.structure;

/** Observed cell state supplied by P085 after read-only world/block comparison. */
public enum CellObservation {
    MATCH,
    MISSING,
    MISMATCH,
    UNKNOWN
}
