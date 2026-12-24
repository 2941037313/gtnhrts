package com.gtnhrts.rts.api.ledger;

/** PENDING is not stock; AVAILABLE belongs to the parent; CONSUMED/RELEASED/LOST are terminal. */
public enum ClaimState {
    PENDING,
    AVAILABLE,
    CONSUMED,
    RELEASED,
    LOST
}
