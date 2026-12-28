package com.gtnhrts.rts.automation.tinkers;

/** Availability of the optional Tinkers integration or of one of its observations. */
public enum TinkersStatus {
    AVAILABLE,
    ABSENT,
    UNSUPPORTED,
    UNAVAILABLE;

    public boolean available() {
        return this == AVAILABLE;
    }
}
