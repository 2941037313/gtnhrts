package com.gtnhrts.rts.archcore.wire.model;

/** Physical site classification supplied by the P098 observation adapter. */
public enum WireSiteClass {
    FREE,
    REPLACEABLE,
    SAME_WIRE,
    OTHER_WIRE,
    MACHINE,
    AVOID,
    UNLOADED,
    UNKNOWN
}
