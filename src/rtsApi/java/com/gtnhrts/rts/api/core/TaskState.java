package com.gtnhrts.rts.api.core;

public enum TaskState {
    DRAFT,
    READY,
    RUNNING,
    WAITING,
    PAUSED,
    NEEDS_ATTENTION,
    RECOVERING,
    COMPLETED,
    FAILED,
    CANCELLED;

    public boolean isTerminal() {
        return this == COMPLETED || this == FAILED || this == CANCELLED;
    }
}
