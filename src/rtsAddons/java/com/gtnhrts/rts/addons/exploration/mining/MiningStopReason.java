package com.gtnhrts.rts.addons.exploration.mining;

/** Stable mining stop/rejection reasons; diagnostic reasons are EXPLORATION.MINING.&lt;REASON&gt;. */
public enum MiningStopReason {
    NO_MEASURED_TARGET,
    DEPOSIT_STALE,
    NO_EXPOSED_FACE,
    UNREACHABLE,
    NO_SAFE_ROUTE,
    HAZARD,
    TOOL_MISSING,
    TOOL_LOW,
    INVENTORY_FULL,
    STORAGE_BLOCKED,
    DEPOSIT_UNCONFIRMED,
    NO_PROGRESS,
    CONTROL_LOST,
    CANCELLED,
    DEPLETED
}
