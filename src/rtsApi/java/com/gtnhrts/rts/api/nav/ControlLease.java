package com.gtnhrts.rts.api.nav;

import com.gtnhrts.rts.api.core.TaskId;
import java.util.Objects;

/** Single automatic execution lease; it is invalid once worldRevision changes. */
public record ControlLease(long leaseId, TaskId taskId, long acquiredAtTick, long worldRevision) {

    public ControlLease {
        if (leaseId < 0) {
            throw new IllegalArgumentException("leaseId must be >= 0");
        }
        Objects.requireNonNull(taskId, "taskId");
        if (acquiredAtTick < 0) {
            throw new IllegalArgumentException("acquiredAtTick must be >= 0");
        }
        if (worldRevision < 0) {
            throw new IllegalArgumentException("worldRevision must be >= 0");
        }
    }
}
