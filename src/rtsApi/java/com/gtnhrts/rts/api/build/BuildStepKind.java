package com.gtnhrts.rts.api.build;

/** Kind of one deterministic build step. */
public enum BuildStepKind {
    PLACE,
    REPLACE,
    REMOVE,
    CONFIGURE,
    WIRE,
    VERIFY
}
