package com.gtnhrts.rts.core.control;

/** Cause recorded for a control transition, no-op or rejection. */
public enum ControlCause {
    INIT,
    PLAYER_OWNERSHIP,
    PAUSE,
    RESUME,
    EMERGENCY_STOP,
    AUTO_AFTER_PLAYER,
    LEASE_ACQUIRED,
    LEASE_RELEASED,
    LEASE_INVALIDATED,
    NOOP,
    REJECTED
}
