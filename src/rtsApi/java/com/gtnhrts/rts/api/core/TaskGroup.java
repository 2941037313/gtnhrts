package com.gtnhrts.rts.api.core;

import java.util.List;
import java.util.Objects;

public record TaskGroup(TaskId parentId, List<TaskId> orderedChildren, long revision) {

    public TaskGroup {
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        orderedChildren = List.copyOf(Objects.requireNonNull(orderedChildren, "orderedChildren"));
    }
}
