package com.gtnhrts.rts.core.control;

/** Ordered input-gate reasons; only {@link #ALLOWED} permits synthetic world input. */
public enum InputGateDecision {
    ALLOWED,
    NOT_AUTO,
    NO_LEASE,
    INPUT_NOT_WORLD,
    LEASE_STALE
}
