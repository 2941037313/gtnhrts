package com.gtnhrts.rts.automation.storage.ae2;

/** Read-only AE2 terminal synchronization states. Only STABLE/EMPTY_CONFIRMED are confirmed. */
public enum Ae2SyncState {
    UNBOUND,
    OPENING,
    SYNCING,
    STABLE,
    EMPTY_CONFIRMED,
    PERMISSION_DENIED,
    OUT_OF_RANGE,
    WINDOW_INTERRUPTED,
    UNAVAILABLE
}
