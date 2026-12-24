package com.gtnhrts.rts.core.task.model;

/** Read-only facts consumed by scheduling/recovery/status projections. */
public record TaskFacts(long stateSinceTick, String waitReasonKey, long waitUntilTick,
        long lastProgressTick, boolean wakeRequested, long createdAtTick, long updatedAtTick) {

    public TaskFacts {
        if (stateSinceTick < 0L || waitUntilTick < 0L || lastProgressTick < 0L
                || createdAtTick < 0L || updatedAtTick < 0L) {
            throw new IllegalArgumentException("task fact ticks must be >= 0");
        }
        if (waitReasonKey != null && waitReasonKey.isEmpty()) {
            throw new IllegalArgumentException("waitReasonKey must be null or non-empty");
        }
    }
}
