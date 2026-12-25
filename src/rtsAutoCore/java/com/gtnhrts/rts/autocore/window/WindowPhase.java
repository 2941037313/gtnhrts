package com.gtnhrts.rts.autocore.window;

/** Pure window protocol phase; IDLE is before any open and is not a C03 session state. */
public enum WindowPhase {
    IDLE, OPENING, CONFIRMED, CLOSING, CLOSED, YIELDED, FAILED
}
