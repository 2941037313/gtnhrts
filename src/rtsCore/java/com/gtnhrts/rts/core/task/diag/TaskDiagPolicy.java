package com.gtnhrts.rts.core.task.diag;

/** Explicit read-only diagnostic policy; the default is a pure constant, not a configuration key. */
public record TaskDiagPolicy(int stallAfterTicks) {

    public TaskDiagPolicy {
        if (stallAfterTicks <= 0) {
            throw new IllegalArgumentException("stallAfterTicks must be > 0");
        }
    }

    public static TaskDiagPolicy defaults() {
        return new TaskDiagPolicy(1200);
    }
}
