package com.gtnhrts.rts.core.task.model;

import com.gtnhrts.rts.api.core.TaskId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/** Ordered children of one parent (null parent is the root queue). */
public record TaskGroupRecord(TaskId parent, List<TaskId> orderedChildren, long revision) {

    public TaskGroupRecord {
        orderedChildren = List.copyOf(Objects.requireNonNull(orderedChildren, "orderedChildren"));
        if (new LinkedHashSet<>(orderedChildren).size() != orderedChildren.size()) {
            throw new IllegalArgumentException("group children must be unique");
        }
        if (revision < 0L) {
            throw new IllegalArgumentException("group revision must be >= 0");
        }
    }

    public TaskGroupRecord withOrder(List<TaskId> order, long nextRevision) {
        return new TaskGroupRecord(parent, new ArrayList<>(Objects.requireNonNull(order, "order")),
                nextRevision);
    }
}
