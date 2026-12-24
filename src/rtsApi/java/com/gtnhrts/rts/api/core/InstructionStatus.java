package com.gtnhrts.rts.api.core;

public enum InstructionStatus {
    INTENT,
    RUN,
    COMPLETED,
    PARTIAL,
    FAILED,
    CANCELLED,
    UNCERTAIN;

    public boolean isTerminal() {
        return this == COMPLETED || this == PARTIAL || this == FAILED
                || this == CANCELLED || this == UNCERTAIN;
    }

    public boolean isConfirmed() {
        return isTerminal() && this != UNCERTAIN;
    }
}
