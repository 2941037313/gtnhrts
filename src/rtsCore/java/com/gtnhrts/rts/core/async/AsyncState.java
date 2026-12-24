package com.gtnhrts.rts.core.async;

/** Lifecycle of one background operation; terminal states never transition again. */
public enum AsyncState {
    QUEUED,
    RUNNING,
    APPLYING,
    APPLIED,
    DISCARDED,
    FAILED,
    CANCELLED,
    REJECTED;

    public boolean isTerminal() {
        return this == APPLIED || this == DISCARDED || this == FAILED
                || this == CANCELLED || this == REJECTED;
    }

    public boolean isActive() {
        return this == QUEUED || this == RUNNING || this == APPLYING;
    }
}
