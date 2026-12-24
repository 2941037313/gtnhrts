package com.gtnhrts.rts.core.task.model;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable persisted task row; TaskView filters internal-only fields and recovery failures. */
public record TaskRecord(
        TaskId id,
        TaskSpec spec,
        TaskState state,
        TaskProgress progress,
        long revision,
        TaskFailure failure,
        InstructionId activeInstruction,
        String waitReasonKey,
        long waitUntilTick,
        boolean wakeRequested,
        long createdAtTick,
        long stateSinceTick,
        long lastProgressTick,
        long updatedAtTick) {

    public TaskRecord {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(progress, "progress");
        if (revision < 1L) {
            throw new IllegalArgumentException("task revision must be >= 1");
        }
        validateSpecLimits(spec);
        if (state == TaskState.FAILED || state == TaskState.NEEDS_ATTENTION) {
            if (failure == null) {
                throw new IllegalArgumentException("FAILED/NEEDS_ATTENTION requires failure");
            }
        } else if (failure != null && state != TaskState.RECOVERING) {
            throw new IllegalArgumentException("failure is only valid for FAILED/NEEDS_ATTENTION/RECOVERING");
        }
        if (state == TaskState.WAITING) {
            if (waitReasonKey == null || waitReasonKey.trim().isEmpty() || waitUntilTick < 0L) {
                throw new IllegalArgumentException("WAITING requires non-blank waitReasonKey and non-negative wake tick");
            }
        } else if (waitReasonKey != null || waitUntilTick != 0L || wakeRequested) {
            throw new IllegalArgumentException("wait fields are only valid in WAITING");
        }
        if (createdAtTick < 0L || stateSinceTick < 0L || lastProgressTick < 0L || updatedAtTick < 0L) {
            throw new IllegalArgumentException("task ticks must be >= 0");
        }
    }

    public static void validateSpecLimits(TaskSpec spec) {
        Objects.requireNonNull(spec, "spec");
        Map<String, String> params = spec.params();
        if (params.size() > 32) {
            throw new IllegalArgumentException("task params exceed 32 entries");
        }
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (entry.getKey().length() > 64 || entry.getValue().length() > 1024) {
                throw new IllegalArgumentException("task param key/value exceeds bound");
            }
        }
    }

    public TaskFacts facts() {
        return new TaskFacts(stateSinceTick, waitReasonKey, waitUntilTick, lastProgressTick,
                wakeRequested, createdAtTick, updatedAtTick);
    }

    public TaskView toView(List<TaskId> children) {
        TaskFailure exposed = state == TaskState.FAILED || state == TaskState.NEEDS_ATTENTION
                ? failure : null;
        return new TaskView(id, spec, state, progress, revision, exposed, children,
                activeInstruction);
    }
}
