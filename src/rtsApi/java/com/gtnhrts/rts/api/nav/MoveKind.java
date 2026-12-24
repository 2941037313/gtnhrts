package com.gtnhrts.rts.api.nav;

/** Legal movement kinds only; digging, placing and bridging are never movement kinds. */
public enum MoveKind {
    WALK,
    JUMP,
    FALL,
    LADDER,
    DOOR,
    SWIM,
    FLY
}
