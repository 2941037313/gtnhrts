package com.gtnhrts.rts.core.task.store;

import java.util.Objects;

/**
 * Read-only wait projection for scheduler wakeup evaluation. wakeAtTick=0 means no timer;
 * woken mirrors TaskRuntime wakeRequested (set when a child reaches a terminal state while
 * its parent is WAITING, cleared when the task leaves WAITING or is explicitly woken).
 */
public record TaskWaitInfo(long wakeAtTick, String reasonKey, boolean woken) {

    public TaskWaitInfo {
        if (wakeAtTick < 0L) {
            throw new IllegalArgumentException("wakeAtTick must be >= 0");
        }
        Objects.requireNonNull(reasonKey, "reasonKey");
        if (reasonKey.trim().isEmpty()) {
            throw new IllegalArgumentException("reasonKey must not be blank");
        }
    }
}
