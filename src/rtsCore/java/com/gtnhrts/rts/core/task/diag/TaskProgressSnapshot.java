package com.gtnhrts.rts.core.task.diag;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import java.util.Objects;
import java.util.OptionalDouble;

/** Immutable progress view. Unknown totals are never turned into a fabricated percentage. */
public record TaskProgressSnapshot(
        TaskId taskId,
        long revision,
        TaskState state,
        int done,
        int total,
        String detailKey,
        long observedAtTick,
        long lastProgressTick,
        boolean stalled) {

    public TaskProgressSnapshot {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(detailKey, "detailKey");
        if (revision < 0L || observedAtTick < 0L || lastProgressTick < 0L) {
            throw new IllegalArgumentException("revision and ticks must be >= 0");
        }
        if (lastProgressTick > observedAtTick) {
            throw new IllegalArgumentException("lastProgressTick must not exceed observedAtTick");
        }
        if (done < 0 || (total >= 0 && done > total)) {
            throw new IllegalArgumentException("done must be >= 0 and <= total when total is known");
        }
    }

    public boolean totalKnown() {
        return total >= 0;
    }

    public OptionalDouble fraction() {
        if (total <= 0) {
            return OptionalDouble.empty();
        }
        return OptionalDouble.of((double) done / (double) total);
    }
}
