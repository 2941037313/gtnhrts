package com.gtnhrts.rts.api.core;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

public record TaskFilter(Set<TaskState> states, TaskKind kind, TaskId parent, boolean topLevelOnly) {

    public TaskFilter {
        states = copyStates(states);
        if (parent != null && topLevelOnly) {
            throw new IllegalArgumentException("parent filter and topLevelOnly are mutually exclusive");
        }
    }

    private static Set<TaskState> copyStates(Set<TaskState> source) {
        Objects.requireNonNull(source, "states");
        LinkedHashSet<TaskState> copy = new LinkedHashSet<>();
        for (TaskState state : source) {
            copy.add(Objects.requireNonNull(state, "state"));
        }
        return Collections.unmodifiableSet(copy);
    }

    public static TaskFilter all() {
        return new TaskFilter(Collections.<TaskState>emptySet(), null, null, false);
    }
}
