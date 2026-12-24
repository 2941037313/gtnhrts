package com.gtnhrts.rts.core.task.diag;

import com.gtnhrts.rts.api.core.TaskAction;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.diag.DiagnosticAction;
import java.util.Locale;
import java.util.Objects;

/** Translates only existing C01 TaskAction values into read-only UI suggestions. */
public final class TaskDiagCommands {

    public static final String START = "task.start";
    public static final String PAUSE = "task.pause";
    public static final String RESUME = "task.resume";
    public static final String CANCEL = "task.cancel";
    public static final String ACKNOWLEDGE = "task.acknowledge";

    private TaskDiagCommands() {
    }

    /**
     * @param requiresConfirm caller's confirmation flag; only CANCEL is confirmable, so all other
     *        actions require false and CANCEL requires true (any other combination is an assembly error)
     */
    public static DiagnosticAction action(TaskAction action, TaskId taskId, boolean requiresConfirm) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(taskId, "taskId");
        String commandType = switch (action) {
            case START -> START;
            case PAUSE -> PAUSE;
            case RESUME -> RESUME;
            case CANCEL -> CANCEL;
            case ACKNOWLEDGE -> ACKNOWLEDGE;
            default -> throw new IllegalArgumentException("TaskAction is not a diagnostic suggestion: " + action);
        };
        if (action == TaskAction.CANCEL ? !requiresConfirm : requiresConfirm) {
            throw new IllegalArgumentException("requiresConfirm is true only for CANCEL");
        }
        return new DiagnosticAction(commandType, "rts.core.taskdiag.action."
                + action.name().toLowerCase(Locale.ROOT), commandType, taskId.canonical(), requiresConfirm);
    }
}
