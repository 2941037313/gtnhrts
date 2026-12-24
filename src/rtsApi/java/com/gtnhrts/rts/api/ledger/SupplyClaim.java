package com.gtnhrts.rts.api.ledger;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.StorageId;
import java.util.Objects;

/** Parent-owned claim on a child's future output; delivered + consumed <= amount. */
public record SupplyClaim(
        ReservationId claimId,
        TaskId parentTaskId,
        TaskId childTaskId,
        ResourceKey key,
        long amount,
        long deliveredAmount,
        long consumedAmount,
        ClaimState state,
        StorageId deliveryStorage,
        long updatedAtTick) {

    public SupplyClaim {
        Objects.requireNonNull(claimId, "claimId");
        Objects.requireNonNull(parentTaskId, "parentTaskId");
        Objects.requireNonNull(childTaskId, "childTaskId");
        Objects.requireNonNull(key, "key");
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be > 0");
        }
        if (deliveredAmount < 0) {
            throw new IllegalArgumentException("deliveredAmount must be >= 0");
        }
        if (consumedAmount < 0) {
            throw new IllegalArgumentException("consumedAmount must be >= 0");
        }
        if (deliveredAmount > amount || consumedAmount > amount - deliveredAmount) {
            throw new IllegalArgumentException("deliveredAmount + consumedAmount must be <= amount");
        }
        Objects.requireNonNull(state, "state");
        if (updatedAtTick < 0) {
            throw new IllegalArgumentException("updatedAtTick must be >= 0");
        }
    }
}
