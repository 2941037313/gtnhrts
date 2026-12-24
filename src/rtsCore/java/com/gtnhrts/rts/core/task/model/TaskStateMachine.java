package com.gtnhrts.rts.core.task.model;

import com.gtnhrts.rts.api.core.TaskAction;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import java.util.Map;

/** Pure user-action transition table; internal runtime transitions enforce their own rules. */
public final class TaskStateMachine {

    private TaskStateMachine() {
    }

    public static boolean isTerminal(TaskState state) {
        return state.isTerminal();
    }

    public static boolean isNonTerminalRepresentable(TaskState state) {
        return state == TaskState.DRAFT || state == TaskState.READY || state == TaskState.RUNNING
                || state == TaskState.WAITING || state == TaskState.PAUSED
                || state == TaskState.NEEDS_ATTENTION || state == TaskState.RECOVERING;
    }

    /**
     * Returns the next state for a valid user action, or throws RTS-CORE-003.
     * READY+START and RECOVERING+CANCEL are included; the caller handles START's no-op write rule.
     */
    public static TaskState onUserAction(TaskId id, TaskState current, TaskAction action, long revision) {
        if (action == TaskAction.CREATE || action == TaskAction.REORDER) {
            throw illegal(id, current, revision, "action");
        }
        if (action == TaskAction.CANCEL) {
            if (current.isTerminal()) {
                throw illegal(id, current, revision, "terminal");
            }
            return TaskState.CANCELLED;
        }
        if (current == TaskState.RECOVERING) {
            throw illegal(id, current, revision, "recovering");
        }
        TaskState next = switch (action) {
            case START -> (current == TaskState.DRAFT || current == TaskState.READY)
                    ? TaskState.READY : null;
            case PAUSE -> (current == TaskState.READY || current == TaskState.RUNNING
                    || current == TaskState.WAITING) ? TaskState.PAUSED : null;
            case RESUME -> current == TaskState.PAUSED ? TaskState.READY : null;
            case ACKNOWLEDGE -> current == TaskState.NEEDS_ATTENTION
                    ? TaskState.PAUSED : null;
            default -> null;
        };
        if (next == null) {
            throw illegal(id, current, revision, "transition");
        }
        return next;
    }

    public static boolean isIdempotentNoop(TaskState current, TaskAction action) {
        return action == TaskAction.START && current == TaskState.READY;
    }

    private static TaskRuleException illegal(TaskId id, TaskState state, long revision, String reason) {
        return new TaskRuleException("RTS-CORE-003", "rts.core.task.illegal-transition",
                Map.of("action", "invalid", "reason", reason), id, revision);
    }
}
