package com.gtnhrts.rts.core.task.model;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Complete immutable `tasks` dataset document (all tasks and groups of one player scope). */
public record TaskDocument(int dataVersion, List<TaskRecord> tasks, List<TaskGroupRecord> groups) {

    public static final int DATA_VERSION = 1;

    public TaskDocument {
        if (dataVersion != DATA_VERSION) {
            throw new IllegalArgumentException("unsupported tasks document dataVersion");
        }
        tasks = List.copyOf(Objects.requireNonNull(tasks, "tasks"));
        groups = List.copyOf(Objects.requireNonNull(groups, "groups"));
        validate(tasks, groups);
    }

    public static TaskDocument empty() {
        return new TaskDocument(DATA_VERSION, List.of(),
                List.of(new TaskGroupRecord(null, List.of(), 0L)));
    }

    private static void validate(List<TaskRecord> tasks, List<TaskGroupRecord> groups) {
        Map<TaskId, TaskRecord> byId = new LinkedHashMap<>();
        for (TaskRecord task : tasks) {
            if (task == null || byId.put(task.id(), task) != null) {
                throw new IllegalArgumentException("null or duplicate task id");
            }
        }
        TaskGroupRecord root = null;
        Map<TaskId, TaskGroupRecord> groupsByParent = new LinkedHashMap<>();
        for (TaskGroupRecord group : groups) {
            if (group == null) {
                throw new IllegalArgumentException("null group");
            }
            if (group.parent() == null) {
                if (root != null) {
                    throw new IllegalArgumentException("duplicate root group");
                }
                root = group;
            } else if (groupsByParent.put(group.parent(), group) != null) {
                throw new IllegalArgumentException("duplicate group parent");
            }
        }
        if (root == null) {
            throw new IllegalArgumentException("missing root group");
        }
        for (TaskId parent : groupsByParent.keySet()) {
            if (!byId.containsKey(parent)) {
                throw new IllegalArgumentException("group references unknown parent");
            }
        }
        for (TaskRecord task : tasks) {
            if (!groupsByParent.containsKey(task.id())) {
                throw new IllegalArgumentException("missing group for task");
            }
        }
        // Every non-root task appears exactly once in its declared parent's ordered group.
        Set<TaskId> placed = new LinkedHashSet<>();
        for (TaskId child : root.orderedChildren()) {
            TaskRecord record = byId.get(child);
            if (record == null || record.spec().parent() != null) {
                throw new IllegalArgumentException("root group child missing or parent mismatch");
            }
            if (!placed.add(child)) {
                throw new IllegalArgumentException("task placed more than once");
            }
        }
        for (Map.Entry<TaskId, TaskGroupRecord> entry : groupsByParent.entrySet()) {
            TaskId parent = entry.getKey();
            for (TaskId child : entry.getValue().orderedChildren()) {
                TaskRecord record = byId.get(child);
                if (record == null || !parent.equals(record.spec().parent())) {
                    throw new IllegalArgumentException("child missing or parent mismatch");
                }
                if (!placed.add(child)) {
                    throw new IllegalArgumentException("task placed more than once");
                }
            }
        }
        if (placed.size() != tasks.size()) {
            throw new IllegalArgumentException("detached task cycle or missing placement");
        }
        // Reachability walk with a visited set rejects self-parent and detached/mixed cycles.
        Set<TaskId> visited = new LinkedHashSet<>();
        visit(root, groupsByParent, visited);
        if (visited.size() != tasks.size()) {
            throw new IllegalArgumentException("task parent cycle or unreachable task");
        }
        for (TaskRecord task : tasks) {
            if (task.state().isTerminal()) {
                TaskGroupRecord children = groupsByParent.get(task.id());
                if (children != null) {
                    for (TaskId child : children.orderedChildren()) {
                        if (!byId.get(child).state().isTerminal()) {
                            throw new IllegalArgumentException("terminal parent has non-terminal child");
                        }
                    }
                }
            }
        }
    }

    private static void visit(TaskGroupRecord group,
            Map<TaskId, TaskGroupRecord> groupsByParent, Set<TaskId> visited) {
        for (TaskId child : group.orderedChildren()) {
            if (!visited.add(child)) {
                throw new IllegalArgumentException("task parent cycle or duplicate child");
            }
            TaskGroupRecord children = groupsByParent.get(child);
            if (children != null) {
                visit(children, groupsByParent, visited);
            }
        }
    }

    public Map<TaskId, TaskRecord> byId() {
        Map<TaskId, TaskRecord> result = new LinkedHashMap<>();
        for (TaskRecord task : tasks) {
            result.put(task.id(), task);
        }
        return result;
    }

    public Map<TaskId, TaskGroupRecord> groupsByParent() {
        Map<TaskId, TaskGroupRecord> result = new LinkedHashMap<>();
        for (TaskGroupRecord group : groups) {
            result.put(group.parent(), group);
        }
        return result;
    }

    public TaskGroupRecord rootGroupRecord() {
        for (TaskGroupRecord group : groups) {
            if (group.parent() == null) {
                return group;
            }
        }
        throw new IllegalStateException("validated document lacks root group");
    }

    /** Returns tasks in root-first preorder, with each group's explicit queue order. */
    public List<TaskRecord> orderedTasks() {
        Map<TaskId, TaskRecord> byId = byId();
        Map<TaskId, TaskGroupRecord> groupsByParent = groupsByParent();
        List<TaskRecord> result = new ArrayList<>();
        collect(rootGroupRecord(), byId, groupsByParent, result);
        return result;
    }

    private static void collect(TaskGroupRecord group, Map<TaskId, TaskRecord> byId,
            Map<TaskId, TaskGroupRecord> groupsByParent, List<TaskRecord> result) {
        for (TaskId child : group.orderedChildren()) {
            TaskRecord task = byId.get(child);
            result.add(task);
            TaskGroupRecord children = groupsByParent.get(child);
            if (children != null) {
                collect(children, byId, groupsByParent, result);
            }
        }
    }
}
