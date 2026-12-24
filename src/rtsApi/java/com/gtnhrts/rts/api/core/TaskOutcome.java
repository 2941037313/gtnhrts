package com.gtnhrts.rts.api.core;

import java.util.Objects;

public record TaskOutcome(
        boolean accepted,
        TaskId taskId,
        TaskAction action,
        TaskState state,
        long revision,
        TaskFailure failure) {

    public TaskOutcome {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(state, "state");
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        if (accepted && failure != null) {
            throw new IllegalArgumentException("accepted outcome must not carry a failure");
        }
        if (!accepted && failure == null) {
            throw new IllegalArgumentException("rejected outcome must carry a failure");
        }
    }
}
