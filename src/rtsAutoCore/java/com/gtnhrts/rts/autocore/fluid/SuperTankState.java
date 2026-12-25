package com.gtnhrts.rts.autocore.fluid;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageId;

/** Single-fluid super-tank state; unknown/mixed observations are represented as UNKNOWN and zero entries. */
public record SuperTankState(
        StorageId storageId,
        SlotRef slot,
        FluidKey fluid,
        long amountMb,
        long capacityMb,
        long observedAt,
        Confidence confidence) {
    public SuperTankState {
        if (storageId == null || slot == null || confidence == null) throw new IllegalArgumentException("tank identity");
        if (!slot.storageId().equals(storageId)) throw new IllegalArgumentException("tank slot storage mismatch");
        if (capacityMb <= 0L || amountMb < 0L || amountMb > capacityMb || observedAt < 0L) {
            throw new IllegalArgumentException("tank amount/capacity");
        }
        if (fluid == null ? amountMb != 0L : amountMb == 0L) {
            throw new IllegalArgumentException("known fluid with zero amount is represented as empty unknown? use null only for unknown/empty");
        }
    }

    public long freeMb() {
        return capacityMb - amountMb;
    }

    public boolean isUnknown() {
        return confidence == Confidence.UNKNOWN;
    }
}
