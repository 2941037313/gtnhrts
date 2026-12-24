package com.gtnhrts.rts.api.build;

/**
 * Action decided for a target cell. {@code ALREADY_MATCHED} and {@code KEEP} never consume
 * materials; {@code KEEP} records a deliberate non-action rather than a matched placement.
 */
public enum CellAction {
    PLACE,
    REPLACE,
    CONFIGURE,
    ALREADY_MATCHED,
    KEEP,
    REMOVE
}
