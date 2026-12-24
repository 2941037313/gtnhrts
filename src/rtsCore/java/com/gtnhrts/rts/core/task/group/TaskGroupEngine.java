package com.gtnhrts.rts.core.task.group;

import com.gtnhrts.rts.api.core.TaskGroup;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Single-writer in-memory group engine; persistence remains P018's responsibility. */
public final class TaskGroupEngine {
    private TaskGroup root;
    private final Map<TaskId, TaskGroup> childGroups = new LinkedHashMap<>();

    public TaskGroupEngine() {
        this.root = new TaskGroup(null, List.of(), 0L);
    }

    private TaskGroupEngine(TaskGroup root, Map<TaskId, TaskGroup> children) {
        this.root = root;
        this.childGroups.putAll(children);
    }

    public TaskGroup rootGroup() { return root; }

    public TaskGroup group(TaskId parentId) {
        if (parentId == null) return root;
        return childGroups.getOrDefault(parentId, new TaskGroup(parentId, List.of(), 0L));
    }

    public TaskGroupSnapshot snapshot() {
        List<TaskGroup> groups = new ArrayList<>();
        groups.add(root);
        groups.addAll(childGroups.values());
        return TaskGroupSnapshot.of(groups);
    }

    public TaskGroup register(TaskView task, TaskView parentOrNull) {
        Objects.requireNonNull(task, "task");
        TaskId id = task.id();
        if (containsMember(id)) deny("RTS-CORE-005", "rts.core.taskgroup.deny.005", Map.of("taskId", id.canonical()));
        TaskId expectedParent = parentOrNull == null ? null : parentOrNull.id();
        if (!Objects.equals(task.spec().parent(), expectedParent)) {
            deny("RTS-CORE-005", "rts.core.taskgroup.deny.005", Map.of("taskId", id.canonical()));
        }
        if (parentOrNull == null) {
            List<TaskId> ordered = new ArrayList<>(root.orderedChildren());
            ordered.add(id);
            root = new TaskGroup(null, ordered, root.revision() + 1L);
            return root;
        }
        if (parentOrNull.id().equals(id)) deny("RTS-CORE-005", "rts.core.taskgroup.deny.005", Map.of("taskId", id.canonical()));
        if (!containsMember(parentOrNull.id())) {
            deny("RTS-CORE-002", "rts.core.taskgroup.deny.002", Map.of("taskId", parentOrNull.id().canonical()));
        }
        if (parentOrNull.state().isTerminal()) {
            deny("RTS-CORE-005", "rts.core.taskgroup.deny.005", Map.of("taskId", parentOrNull.id().canonical()));
        }
        TaskGroup old = childGroups.get(parentOrNull.id());
        List<TaskId> ordered = old == null ? new ArrayList<>() : new ArrayList<>(old.orderedChildren());
        ordered.add(id);
        TaskGroup updated = new TaskGroup(parentOrNull.id(), ordered, old == null ? 1L : old.revision() + 1L);
        childGroups.put(parentOrNull.id(), updated);
        return updated;
    }

    public TaskGroup reorder(TaskId parentOrNull, List<TaskId> ordered, long expectedRevision) {
        TaskGroup current = parentOrNull == null ? root : childGroups.get(parentOrNull);
        if (current == null) {
            deny("RTS-CORE-002", "rts.core.taskgroup.deny.002",
                    Map.of("taskId", parentOrNull == null ? "root" : parentOrNull.canonical()));
        }
        if (current.revision() != expectedRevision) {
            deny("RTS-CORE-004", "rts.core.taskgroup.deny.004",
                    Map.of("expectedRevision", Long.toString(expectedRevision),
                            "actualRevision", Long.toString(current.revision())));
        }
        if (!validPermutation(current.orderedChildren(), ordered)) {
            deny("RTS-CORE-005", "rts.core.taskgroup.deny.005", Map.of());
        }
        if (current.orderedChildren().equals(ordered)) return current;
        TaskGroup updated = new TaskGroup(parentOrNull, List.copyOf(ordered), current.revision() + 1L);
        if (parentOrNull == null) root = updated;
        else childGroups.put(parentOrNull, updated);
        return updated;
    }

    public List<TaskId> cascadeCancelOrder(TaskId parentId, Map<TaskId, TaskView> views) {
        Objects.requireNonNull(parentId, "parentId");
        Objects.requireNonNull(views, "views");
        if (!views.containsKey(parentId)) {
            deny("RTS-CORE-002", "rts.core.taskgroup.deny.002", Map.of("taskId", parentId.canonical()));
        }
        List<TaskId> result = new ArrayList<>();
        Set<TaskId> visited = new HashSet<>();
        collectDescendants(parentId, views, visited, result);
        return List.copyOf(result);
    }

    private void collectDescendants(TaskId parentId, Map<TaskId, TaskView> views,
            Set<TaskId> visited, List<TaskId> result) {
        TaskGroup group = childGroups.get(parentId);
        if (group == null) return;
        for (TaskId childId : group.orderedChildren()) {
            TaskView child = views.get(childId);
            if (child == null) {
                deny("RTS-CORE-002", "rts.core.taskgroup.deny.002", Map.of("taskId", childId.canonical()));
            }
            if (!visited.add(childId)) continue;
            if (!child.state().isTerminal()) result.add(childId);
            collectDescendants(childId, views, visited, result);
        }
    }

    public static TaskGroupEngine restore(TaskGroupSnapshot snapshot, Map<TaskId, TaskView> views) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(views, "views");
        TaskGroup root = null;
        Map<TaskId, TaskGroup> children = new LinkedHashMap<>();
        Set<TaskId> seen = new HashSet<>();
        for (TaskGroup group : snapshot.groups()) {
            if (group == null) deny("RTS-CORE-012", "rts.core.taskgroup.deny.012", Map.of());
            if (group.parentId() == null) {
                if (root != null) deny("RTS-CORE-012", "rts.core.taskgroup.deny.012", Map.of());
                root = group;
            } else if (!group.orderedChildren().isEmpty()) {
                if (children.put(group.parentId(), group) != null) {
                    deny("RTS-CORE-012", "rts.core.taskgroup.deny.012", Map.of());
                }
                if (!views.containsKey(group.parentId())) {
                    deny("RTS-CORE-012", "rts.core.taskgroup.deny.012",
                            Map.of("taskId", group.parentId().canonical()));
                }
            }
        }
        if (root == null) deny("RTS-CORE-012", "rts.core.taskgroup.deny.012", Map.of());
        for (Map.Entry<TaskId, TaskView> entry : views.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || !entry.getKey().equals(entry.getValue().id())) {
                deny("RTS-CORE-012", "rts.core.taskgroup.deny.012", Map.of());
            }
        }
        for (TaskId id : root.orderedChildren()) {
            if (id == null || !seen.add(id)) deny("RTS-CORE-012", "rts.core.taskgroup.deny.012", Map.of());
            TaskView view = views.get(id);
            if (view == null || view.spec().parent() != null) {
                deny("RTS-CORE-012", "rts.core.taskgroup.deny.012", Map.of());
            }
        }
        List<TaskId> parents = new ArrayList<>(children.keySet());
        parents.sort(Comparator.comparing(TaskId::canonical));
        for (TaskId parentId : parents) {
            TaskGroup group = children.get(parentId);
            for (TaskId id : group.orderedChildren()) {
                if (id == null || !seen.add(id)) deny("RTS-CORE-012", "rts.core.taskgroup.deny.012", Map.of());
                TaskView view = views.get(id);
                if (view == null || !parentId.equals(view.spec().parent())) {
                    deny("RTS-CORE-012", "rts.core.taskgroup.deny.012", Map.of());
                }
            }
        }
        for (TaskView view : views.values()) {
            if (!seen.contains(view.id())) deny("RTS-CORE-012", "rts.core.taskgroup.deny.012", Map.of());
            Set<TaskId> path = new HashSet<>();
            TaskId current = view.id();
            while (current != null) {
                if (!path.add(current)) deny("RTS-CORE-012", "rts.core.taskgroup.deny.012", Map.of());
                TaskView node = views.get(current);
                if (node == null) deny("RTS-CORE-012", "rts.core.taskgroup.deny.012", Map.of());
                current = node.spec().parent();
            }
        }
        return new TaskGroupEngine(root, children);
    }

    private boolean containsMember(TaskId id) {
        if (root.orderedChildren().contains(id)) return true;
        for (TaskGroup group : childGroups.values()) if (group.orderedChildren().contains(id)) return true;
        return false;
    }

    private static boolean validPermutation(List<TaskId> current, List<TaskId> ordered) {
        if (ordered == null || ordered.size() != current.size()) return false;
        Set<TaskId> seen = new HashSet<>();
        for (TaskId id : ordered) {
            if (id == null || !seen.add(id)) return false;
        }
        return seen.equals(new HashSet<>(current));
    }

    private static void deny(String code, String key, Map<String, String> args) {
        throw new TaskGroupDeniedException(code, key, args, "RTS-CORE-004".equals(code));
    }
}
