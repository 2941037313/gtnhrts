package com.gtnhrts.rts.api.storage;

import java.util.List;
import java.util.Objects;

/** Read-only plan without execution facts; each batch is judged by receipts. */
public record TransferPlan(
        String planId,
        StorageRef from,
        StorageRef to,
        TransferPolicy policy,
        List<TransferStep> steps,
        long createdAtTick) {

    public TransferPlan {
        Objects.requireNonNull(planId, "planId");
        if (planId.isEmpty()) {
            throw new IllegalArgumentException("planId must not be empty");
        }
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(policy, "policy");
        steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
        for (int i = 0; i < steps.size(); i++) {
            if (steps.get(i).index() != i) {
                throw new IllegalArgumentException("step indices must be contiguous from 0");
            }
        }
        if (createdAtTick < 0) {
            throw new IllegalArgumentException("createdAtTick must be >= 0");
        }
    }
}
