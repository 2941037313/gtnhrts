package com.gtnhrts.rts.core.ledger;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.ledger.ReservationId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.Objects;

/** Backing parent-owned OUTPUT balance for one delivered supply claim. */
public record ClaimHold(
        ReservationId claimId,
        TaskId parentTaskId,
        ResourceKey key,
        long remaining,
        long confirmed,
        long updatedAtTick) {

    public ClaimHold {
        Objects.requireNonNull(claimId, "claimId");
        Objects.requireNonNull(parentTaskId, "parentTaskId");
        Objects.requireNonNull(key, "key");
        if (remaining < 0L || confirmed < 0L || updatedAtTick < 0L) {
            throw new IllegalArgumentException("hold quantities and tick must be >= 0");
        }
    }
}
