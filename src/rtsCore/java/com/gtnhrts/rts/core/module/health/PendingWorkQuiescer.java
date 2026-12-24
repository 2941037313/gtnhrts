package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.List;
import java.util.Objects;

/** Adapter that stops new commands, cancels intents, and yields input/cursor/window ownership. */
@FunctionalInterface
public interface PendingWorkQuiescer {
    QuiesceResult quiesce(ModuleId id, PendingWork before, long tick);

    record QuiesceResult(PendingWork remaining, List<TaskId> attentionTasks) {
        public QuiesceResult {
            Objects.requireNonNull(remaining, "remaining");
            attentionTasks = List.copyOf(Objects.requireNonNull(attentionTasks, "attentionTasks"));
        }
    }
}
