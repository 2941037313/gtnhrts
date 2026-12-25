package com.gtnhrts.rts.autocore.recipe.direction;

public enum RouteRejectionReason {
    INVALID_RECIPE,
    NOT_PRODUCER,
    CHANCED_TARGET_DISALLOWED,
    PIN_DISABLED,
    PIN_INFEASIBLE,
    RECYCLE_DISABLED,
    RECYCLE_NOT_PINNED,
    PASSIVE_LINE,
    MANUAL_ONLY,
    TARGET_PROTECTED,
    SELF_LOOP,
    RESERVED_TOOL_PROTECTED
}
