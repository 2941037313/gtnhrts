package com.gtnhrts.rts.core.action;

/** Cancellation causes in strictly increasing priority order; later higher priority causes win. */
public enum AbortCause {
    PAUSE,
    PLAYER_YIELD,
    TASK_CANCEL,
    EMERGENCY_STOP,
    TIMEOUT;

    public boolean outranks(AbortCause other) {
        return other != null && ordinal() > other.ordinal();
    }
}
