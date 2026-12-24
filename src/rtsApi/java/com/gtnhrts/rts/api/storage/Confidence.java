package com.gtnhrts.rts.api.storage;

/** Only CONFIRMED and OBSERVED may back reservations or execution; UNKNOWN is not zero. */
public enum Confidence {
    CONFIRMED,
    OBSERVED,
    ESTIMATED,
    UNKNOWN
}
