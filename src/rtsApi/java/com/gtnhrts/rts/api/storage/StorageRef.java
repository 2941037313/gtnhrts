package com.gtnhrts.rts.api.storage;

import java.util.Objects;

/** Storage identity plus provider id (e.g. vanilla.chest, drawer, gt.tank, ae2.terminal). */
public record StorageRef(StorageId id, String providerId) {

    public StorageRef {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(providerId, "providerId");
    }
}
