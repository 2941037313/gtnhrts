package com.gtnhrts.rts.core.recovery;

import com.gtnhrts.rts.api.core.TaskId;
import java.util.Objects;

public record RecoveryTaskOutcome(TaskId taskId, Disposition disposition) {
    public enum Disposition { PAUSED, NEEDS_ATTENTION }
    public RecoveryTaskOutcome {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(disposition, "disposition");
    }
}
