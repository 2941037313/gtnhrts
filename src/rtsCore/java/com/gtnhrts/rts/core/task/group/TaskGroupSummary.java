package com.gtnhrts.rts.core.task.group;

import com.gtnhrts.rts.api.core.TaskGroup;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Read-only aggregate of a group's direct children; never mutates parent progress. */
public record TaskGroupSummary(TaskId parentId, long groupRevision, List<TaskId> orderedChildren,
        int completed, int failed, int cancelled, int active, int done, int total,
        boolean hasNonTerminal) {
    public TaskGroupSummary {
        if (groupRevision < 0L || completed < 0 || failed < 0 || cancelled < 0 || active < 0
                || done < 0 || total < -1) throw new IllegalArgumentException("invalid summary counts");
        orderedChildren = List.copyOf(Objects.requireNonNull(orderedChildren, "orderedChildren"));
    }

    public static TaskGroupSummary aggregate(TaskGroup group, Map<TaskId, TaskView> views) {
        Objects.requireNonNull(group, "group");
        Objects.requireNonNull(views, "views");
        int completed = 0, failed = 0, cancelled = 0, active = 0, done = 0;
        boolean allTotals = true;
        int total = 0;
        for (TaskId id : group.orderedChildren()) {
            TaskView view = views.get(id);
            if (view == null) {
                throw new TaskGroupDeniedException("RTS-CORE-002", "rts.core.taskgroup.deny.002",
                        Map.of("taskId", id.canonical()), false);
            }
            done += view.progress().done();
            if (view.progress().total() < 0) allTotals = false;
            else total += view.progress().total();
            switch (view.state()) {
                case COMPLETED -> completed++;
                case FAILED -> failed++;
                case CANCELLED -> cancelled++;
                default -> active++;
            }
        }
        return new TaskGroupSummary(group.parentId(), group.revision(), group.orderedChildren(),
                completed, failed, cancelled, active, done, allTotals ? total : -1, active > 0);
    }
}
