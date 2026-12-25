package com.gtnhrts.rts.architect.hologram;

/** Terminal decision for one adapter evaluation; GUIDED is not success and only readback can confirm. */
public enum HologramOutcome {
    READY,
    GUIDED,
    READBACK_CONFIRMED,
    DEGRADED_RTS,
    MANUAL_GUIDE,
    BLOCKED
}
