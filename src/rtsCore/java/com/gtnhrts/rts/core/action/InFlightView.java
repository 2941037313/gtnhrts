package com.gtnhrts.rts.core.action;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.TaskId;

/** Read-only in-flight instruction view; never carries the handler, args or raw observations. */
public record InFlightView(
        InstructionId id,
        TaskId taskId,
        long taskRevision,
        String handlerKind,
        long startedAtTick,
        long deadlineAtTick,
        boolean cancelRequested,
        AbortCause cancelCause,
        boolean resultPending) {

    public InFlightView {
        if (id == null || taskId == null || handlerKind == null || handlerKind.isEmpty()) {
            throw new IllegalArgumentException("in-flight identity fields must be present");
        }
        if (taskRevision < 0 || startedAtTick < 0 || deadlineAtTick < startedAtTick) {
            throw new IllegalArgumentException("in-flight ticks/revision are inconsistent");
        }
        if (cancelRequested != (cancelCause != null)) {
            throw new IllegalArgumentException("cancelCause must be present exactly when cancelRequested is true");
        }
    }
}
