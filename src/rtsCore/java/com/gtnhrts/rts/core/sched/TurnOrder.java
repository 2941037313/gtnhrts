package com.gtnhrts.rts.core.sched;

import com.gtnhrts.rts.api.core.TaskGroup;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskView;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Deterministic root-first preorder flattening of task groups. */
public final class TurnOrder {
    private TurnOrder() { }

    public static List<TaskId> flatten(TaskSchedulePort port, List<TaskView> snapshots) {
        Set<TaskId> known = new LinkedHashSet<>();
        for (TaskView view : snapshots) if (view != null) known.add(view.id());
        Set<TaskId> visited = new LinkedHashSet<>();
        List<TaskId> result = new ArrayList<>();
        visit(port, port.rootGroup(), known, visited, result);
        return List.copyOf(result);
    }

    private static void visit(TaskSchedulePort port, TaskGroup group, Set<TaskId> known,
            Set<TaskId> visited, List<TaskId> out) {
        if (group == null) return;
        for (TaskId id : group.orderedChildren()) {
            if (id == null || !known.contains(id) || !visited.add(id)) continue;
            out.add(id);
            visit(port, port.group(id), known, visited, out);
        }
    }
}
