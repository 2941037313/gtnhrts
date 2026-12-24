package com.gtnhrts.rts.api.world;

/** Confidence of a world observation; only CONFIRMED and OBSERVED may back execution. */
public enum Confidence {
    CONFIRMED,
    OBSERVED,
    ESTIMATED,
    UNKNOWN
}
