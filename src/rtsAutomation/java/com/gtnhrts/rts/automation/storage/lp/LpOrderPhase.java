package com.gtnhrts.rts.automation.storage.lp;

/** Order phases mirroring C05 LpOrderState names; there is deliberately no CANCELLED value. */
public enum LpOrderPhase {
    RECORDED,
    SUBMITTED,
    AWAITING,
    PARTIAL,
    FULFILLED,
    TIMEOUT,
    WINDOW_INTERRUPTED,
    STALE;

    public boolean confirmedTerminal() {
        return this == FULFILLED || this == TIMEOUT || this == STALE;
    }

    public boolean outstanding() {
        return !confirmedTerminal();
    }
}
