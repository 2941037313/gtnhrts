package com.gtnhrts.rts.core.task.queue;

import com.gtnhrts.rts.api.core.TaskGroup;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.core.task.group.TaskGroupDeniedException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Stateless queue projection; never filters by state, never selects or reorders tasks. */
public final class QueueOrder {
    private QueueOrder() { }

    public static QueueSnapshot snapshot(TaskGroup group, Map<TaskId, TaskView> views) {
        Objects.requireNonNull(group, "group");
        Objects.requireNonNull(views, "views");
        List<TaskView> members = new ArrayList<>();
        for (TaskId id : group.orderedChildren()) {
            TaskView view = views.get(id);
            if (view == null) {
                throw new TaskGroupDeniedException("RTS-CORE-002", "rts.core.taskgroup.deny.002",
                        Map.of("taskId", id.canonical()), false);
            }
            members.add(view);
        }
        return new QueueSnapshot(group, members);
    }

    public static int position(QueueSnapshot snapshot, TaskId id) {
        return Objects.requireNonNull(snapshot, "snapshot").position(id);
    }

    public static Optional<TaskView> head(QueueSnapshot snapshot) {
        return Objects.requireNonNull(snapshot, "snapshot").head();
    }

    public static Optional<TaskView> next(QueueSnapshot snapshot, TaskId id) {
        return Objects.requireNonNull(snapshot, "snapshot").next(id);
    }

    public static List<TaskId> orderedIds(QueueSnapshot snapshot) {
        return Objects.requireNonNull(snapshot, "snapshot").orderedIds();
    }
}
