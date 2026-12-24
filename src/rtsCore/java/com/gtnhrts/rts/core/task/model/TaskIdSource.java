package com.gtnhrts.rts.core.task.model;

import com.gtnhrts.rts.api.core.TaskId;
import java.util.UUID;

/** Source of fresh, never-reused task identifiers; production uses random UUIDs. */
@FunctionalInterface
public interface TaskIdSource {

    TaskId next();

    static TaskIdSource random() {
        return () -> TaskId.of(UUID.randomUUID());
    }
}
