package com.gtnhrts.rts.addons.bees.model;

/**
 * Derived hive state. UNKNOWN means the hive was not loaded/readable/actionable; it is never
 * collapsed into EMPTY or IDLE.
 */
public enum BeeHiveState {
    EMPTY,
    BREEDING,
    PRODUCING,
    IDLE,
    BLOCKED,
    UNKNOWN
}
