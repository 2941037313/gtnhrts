package com.gtnhrts.rts.api.storage;

/** CONFIRMED/PARTIAL are confirmed facts; CANCELLED means confirmed never sent/no change. */
public enum ReceiptState {
    CONFIRMED,
    PARTIAL,
    UNCONFIRMED,
    LOST,
    CANCELLED
}
