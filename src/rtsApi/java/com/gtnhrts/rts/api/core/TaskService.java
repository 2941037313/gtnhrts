package com.gtnhrts.rts.api.core;

import java.util.List;
import java.util.Optional;

public interface TaskService {

    TaskOutcome create(TaskSpec spec);

    TaskOutcome apply(TaskId id, TaskAction action, long expectedRevision);

    TaskOutcome reorder(TaskId parentOrNull, List<TaskId> orderedChildren, long expectedRevision);

    Optional<TaskView> find(TaskId id);

    List<TaskView> list(TaskFilter filter);

    TaskGroup rootGroup();

    TaskGroup group(TaskId parentId);
}
