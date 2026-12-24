package com.gtnhrts.rts.core.task.group;

import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskView;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Stateless parent/child attach and completion guards. */
public final class ParentChildRules {
    private ParentChildRules() { }

    public static Optional<TaskFailure> checkAttach(TaskId childId, TaskView parent) {
        Objects.requireNonNull(childId, "childId");
        if (parent == null) return Optional.of(failure("RTS-CORE-002", "rts.core.taskgroup.deny.002", Map.of()));
        if (parent.id().equals(childId)) {
            return Optional.of(failure("RTS-CORE-005", "rts.core.taskgroup.deny.005", Map.of("taskId", childId.canonical())));
        }
        if (parent.state().isTerminal()) {
            return Optional.of(failure("RTS-CORE-005", "rts.core.taskgroup.deny.005", Map.of("taskId", parent.id().canonical())));
        }
        if (childId.equals(parent.spec().parent())) {
            return Optional.of(failure("RTS-CORE-005", "rts.core.taskgroup.deny.005", Map.of("taskId", childId.canonical())));
        }
        return Optional.empty();
    }

    public static Optional<TaskFailure> checkComplete(TaskView parent, List<TaskView> children,
            boolean hasInFlightInstruction) {
        Objects.requireNonNull(parent, "parent");
        Objects.requireNonNull(children, "children");
        if (hasInFlightInstruction) {
            return Optional.of(failure("RTS-CORE-008", "rts.core.taskgroup.deny.008",
                    Map.of("taskId", parent.id().canonical())));
        }
        int nonTerminal = 0;
        for (TaskView child : children) {
            Objects.requireNonNull(child, "child");
            if (!child.state().isTerminal()) nonTerminal++;
        }
        if (nonTerminal > 0) {
            return Optional.of(failure("RTS-CORE-005", "rts.core.taskgroup.deny.005",
                    Map.of("taskId", parent.id().canonical(), "count", Integer.toString(nonTerminal))));
        }
        return Optional.empty();
    }

    private static TaskFailure failure(String code, String key, Map<String, String> args) {
        return new TaskFailure(code, key, args, false);
    }
}
