package com.gtnhrts.rts.addons.research.puzzle;

public enum PuzzleAutoStopReason {
    COMPLETED,
    NO_BOARD,
    NO_PROOF,
    NOT_CONFIRMED,
    INTERACTION_REJECTED,
    WINDOW_CLOSED,
    PLAYER_OR_WINDOW_CHANGED,
    BOARD_UNCHANGED,
    BOARD_INCONSISTENT,
    STEP_LIMIT
}
