package com.gtnhrts.rts.api.core;

import java.util.List;
import java.util.Objects;

public record TaskView(
        TaskId id,
        TaskSpec spec,
        TaskState state,
        TaskProgress progress,
        long revision,
        TaskFailure failure,
        List<TaskId> children,
        InstructionId activeInstruction) {

    public TaskView {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(progress, "progress");
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        if (failure != null && state != TaskState.FAILED && state != TaskState.NEEDS_ATTENTION) {
            throw new IllegalArgumentException("failure is only valid for FAILED or NEEDS_ATTENTION");
        }
        children = List.copyOf(Objects.requireNonNull(children, "children"));
    }
}
