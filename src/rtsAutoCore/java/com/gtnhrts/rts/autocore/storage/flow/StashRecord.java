package com.gtnhrts.rts.autocore.storage.flow;

import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.StorageId;
import java.util.Objects;

/** Evidence of a confirmed stash; P043 never persists it (the driver owns persistence). */
public record StashRecord(String stashId, StorageId storage, ResourceKey key, long amount, int slotIndex,
        long recordedAtTick) {
    public StashRecord {
        Objects.requireNonNull(stashId, "stashId");
        if (stashId.isBlank() || stashId.length() > 128) {
            throw new IllegalArgumentException("stashId must be 1..128 non-blank chars");
        }
        Objects.requireNonNull(storage, "storage");
        Objects.requireNonNull(key, "key");
        if (amount <= 0 || slotIndex < -1 || recordedAtTick < 0) {
            throw new IllegalArgumentException("stash amount>0, slot>=-1 and tick>=0 required");
        }
    }
}
