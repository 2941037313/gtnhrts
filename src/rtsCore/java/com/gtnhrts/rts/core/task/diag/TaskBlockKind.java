package com.gtnhrts.rts.core.task.diag;

/** The single primary explanation for why a non-terminal task is not currently executing. */
public enum TaskBlockKind {
    NOT_STARTED,
    QUEUED,
    WAITING_TURN,
    WAITING_TIMED,
    WAITING_EXTERNAL,
    WAITING_CHILD,
    WAITING_PLAYER,
    PAUSED,
    EMERGENCY_STOPPED,
    NEEDS_ATTENTION,
    RECOVERING,
    STALLED
}
