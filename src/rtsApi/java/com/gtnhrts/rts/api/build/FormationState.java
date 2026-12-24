package com.gtnhrts.rts.api.build;

/**
 * Three-state multiblock formation result for build verification. There is no fourth state:
 * finishing placement or a DONE projection never implies {@code FORMED}, and {@code UNKNOWN} is
 * never cached as success.
 */
public enum FormationState {
    FORMED,
    INCOMPLETE,
    UNKNOWN
}
