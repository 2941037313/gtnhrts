package com.gtnhrts.rts.core.task.queue;

import com.gtnhrts.rts.api.core.TaskGroup;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskView;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Immutable ordered members; terminal tasks stay in their original positions. */
public record QueueSnapshot(TaskGroup group, List<TaskView> members) {
    public QueueSnapshot {
        Objects.requireNonNull(group, "group");
        members = List.copyOf(Objects.requireNonNull(members, "members"));
        if (members.size() != group.orderedChildren().size()) {
            throw new IllegalArgumentException("members must match group orderedChildren");
        }
        for (int i = 0; i < members.size(); i++) {
            if (!group.orderedChildren().get(i).equals(members.get(i).id())) {
                throw new IllegalArgumentException("members must follow group order");
            }
        }
    }

    public List<TaskId> orderedIds() { return group.orderedChildren(); }

    public int position(TaskId id) {
        if (id == null) return -1;
        return group.orderedChildren().indexOf(id);
    }

    public Optional<TaskView> head() {
        return members.isEmpty() ? Optional.empty() : Optional.of(members.get(0));
    }

    public Optional<TaskView> next(TaskId id) {
        int index = position(id);
        if (index < 0 || index + 1 >= members.size()) return Optional.empty();
        return Optional.of(members.get(index + 1));
    }
}
