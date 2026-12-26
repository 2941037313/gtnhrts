package com.gtnhrts.rts.autocore.storage.flow;

import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Same-tick read-only facts. UNKNOWN/unlisted storages are unavailable, never observed empty. */
public record FlowObservation(long tick, List<StorageSnapshot> storages, StorageSnapshot playerInventory,
        Set<StorageId> unavailable) {
    public FlowObservation {
        if (tick < 0) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        storages = List.copyOf(Objects.requireNonNull(storages, "storages"));
        Objects.requireNonNull(playerInventory, "playerInventory");
        unavailable = Set.copyOf(Objects.requireNonNull(unavailable, "unavailable"));
    }
}
