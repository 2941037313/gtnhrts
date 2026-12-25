package com.gtnhrts.rts.automation.interact.actions;

/** Pure per-instruction action state; terminal states are never restarted by this package. */
public enum ActionState {
    INIT, MOVING, AIMING, READY, SENT, VERIFYING, DONE, FAILED, YIELDED, CANCELLED;

    public boolean terminal() {
        return this == DONE || this == FAILED || this == YIELDED || this == CANCELLED;
    }
}
