package com.gtnhrts.rts.core.task.group;

import com.gtnhrts.rts.api.core.TaskGroup;
import com.gtnhrts.rts.api.core.TaskId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Immutable group snapshot: root first, then non-empty child groups by parent id. */
public record TaskGroupSnapshot(List<TaskGroup> groups) {
    public TaskGroupSnapshot {
        groups = List.copyOf(Objects.requireNonNull(groups, "groups"));
    }

    public static TaskGroupSnapshot of(List<TaskGroup> source) {
        Objects.requireNonNull(source, "groups");
        TaskGroup root = null;
        List<TaskGroup> children = new ArrayList<>();
        Set<TaskId> parents = new HashSet<>();
        for (TaskGroup group : source) {
            Objects.requireNonNull(group, "group");
            if (group.parentId() == null) {
                if (root != null) throw new IllegalArgumentException("duplicate root group");
                root = group;
            } else {
                if (!parents.add(group.parentId())) throw new IllegalArgumentException("duplicate child group");
                if (!group.orderedChildren().isEmpty()) children.add(group);
            }
        }
        if (root == null) throw new IllegalArgumentException("root group is required");
        children.sort(Comparator.comparing(g -> g.parentId().canonical()));
        List<TaskGroup> normalized = new ArrayList<>();
        normalized.add(root);
        normalized.addAll(children);
        return new TaskGroupSnapshot(normalized);
    }

    public TaskGroup root() {
        for (TaskGroup group : groups) if (group.parentId() == null) return group;
        throw new IllegalStateException("snapshot has no root group");
    }

    public Optional<TaskGroup> find(TaskId parentId) {
        for (TaskGroup group : groups) {
            if (Objects.equals(group.parentId(), parentId)) return Optional.of(group);
        }
        return Optional.empty();
    }
}
