package com.gtnhrts.rts.api.storage;

import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.resource.Unit;
import java.util.Objects;

/** One planned move; amount is always positive and unit must match the key. */
public record TransferStep(
        int index,
        SlotRef from,
        SlotRef to,
        ResourceKey key,
        long amount,
        Unit unit,
        boolean wholeContainer) {

    public TransferStep {
        if (index < 0) {
            throw new IllegalArgumentException("index must be >= 0");
        }
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(key, "key");
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be > 0");
        }
        Objects.requireNonNull(unit, "unit");
        if (unit != key.unit()) {
            throw new IllegalArgumentException("unit must match key.unit()");
        }
    }
}
