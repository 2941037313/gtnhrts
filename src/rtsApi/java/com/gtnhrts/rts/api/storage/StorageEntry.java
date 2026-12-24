package com.gtnhrts.rts.api.storage;

import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.resource.Unit;
import java.util.Objects;

/** One observed physical entry; slotCapacity 0 means unknown/not applicable. */
public record StorageEntry(
        SlotRef slot,
        ResourceKey key,
        long amount,
        Unit unit,
        int slotCapacity,
        Confidence confidence,
        long observedAt) {

    public StorageEntry {
        Objects.requireNonNull(slot, "slot");
        Objects.requireNonNull(key, "key");
        if (amount < 0) {
            throw new IllegalArgumentException("amount must be >= 0");
        }
        Objects.requireNonNull(unit, "unit");
        if (unit != key.unit()) {
            throw new IllegalArgumentException("unit must match key.unit()");
        }
        if (slotCapacity < 0) {
            throw new IllegalArgumentException("slotCapacity must be >= 0");
        }
        Objects.requireNonNull(confidence, "confidence");
        if (observedAt < 0) {
            throw new IllegalArgumentException("observedAt must be >= 0");
        }
    }
}
