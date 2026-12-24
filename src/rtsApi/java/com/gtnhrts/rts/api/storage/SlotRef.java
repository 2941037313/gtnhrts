package com.gtnhrts.rts.api.storage;

import java.util.Objects;

/** Concrete slot index >= 0, or -1 for a storage-level aggregate/virtual reference. */
public record SlotRef(StorageId storageId, int index) {

    public SlotRef {
        Objects.requireNonNull(storageId, "storageId");
        if (index < -1) {
            throw new IllegalArgumentException("index must be >= -1");
        }
    }
}
