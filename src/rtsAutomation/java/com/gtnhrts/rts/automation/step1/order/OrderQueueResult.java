package com.gtnhrts.rts.automation.step1.order;

import com.gtnhrts.rts.api.core.TaskOutcome;
import com.gtnhrts.rts.api.core.TaskState;

/**
 * Result of one order queue action or intake call. W7 maps {@code accepted/code/messageKey} onto
 * {@code CommandResult}; W6 may read the same fields from the command data/UI bridge.
 */
public record OrderQueueResult(boolean accepted, String taskId, String code, String messageKey,
        TaskState state, long revision, boolean resumePending, boolean deferred) {

    public OrderQueueResult {
        taskId = taskId == null ? "" : taskId;
        code = code == null ? "" : code;
        messageKey = messageKey == null ? "" : messageKey;
        state = state == null ? TaskState.DRAFT : state;
    }

    public static OrderQueueResult ok(String taskId, TaskState state, long revision) {
        return new OrderQueueResult(true, taskId, "", OrderCodes.MSG_OK, state, revision, false, false);
    }

    public static OrderQueueResult ok(String taskId, TaskState state, long revision, String messageKey,
            boolean resumePending, boolean deferred) {
        return new OrderQueueResult(true, taskId, "", messageKey, state, revision, resumePending,
                deferred);
    }

    public static OrderQueueResult rejected(String taskId, String code, String messageKey, TaskState state,
            long revision) {
        return new OrderQueueResult(false, taskId, code, messageKey, state, revision, false, false);
    }

    /** Converts a rejected {@link TaskOutcome} from TaskService into a queue result. */
    public static OrderQueueResult fromOutcome(TaskOutcome outcome) {
        if (outcome.accepted()) {
            return new OrderQueueResult(true, outcome.taskId().canonical(), "", OrderCodes.MSG_OK,
                    outcome.state(), outcome.revision(), false, false);
        }
        String code = outcome.failure() == null ? OrderCodes.CODE_BAD_STATE : outcome.failure().code();
        String key = outcome.failure() == null ? OrderCodes.MSG_BAD_STATE : outcome.failure().messageKey();
        return rejected(outcome.taskId() == null ? "" : outcome.taskId().canonical(), code, key,
                outcome.state(), outcome.revision());
    }
}
