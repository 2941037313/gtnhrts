package com.gtnhrts.rts.core.action;

/** Reconstructed execution phase from the append-only instruction journal. */
public enum JournalPhase {
    UNSENT,
    DISPATCHED,
    UNCERTAIN,
    TERMINAL
}
