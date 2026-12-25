package com.gtnhrts.rts.automation.interact.actions;

/** Execution receipt status; only ACCEPTED with readback and PARTIAL can record an effect. */
public enum ActionStatus {
    NOT_SENT, SENT, ACCEPTED, PARTIAL, REJECTED, TIMEOUT, UNKNOWN
}
