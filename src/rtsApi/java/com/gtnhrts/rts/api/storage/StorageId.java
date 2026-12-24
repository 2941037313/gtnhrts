package com.gtnhrts.rts.api.storage;

import java.util.Objects;

/** Opaque stable storage id: scope + position/network identity + type; never reused across worlds. */
public record StorageId(String value) {

    public StorageId {
        Objects.requireNonNull(value, "value");
        if (value.isEmpty()) {
            throw new IllegalArgumentException("value must not be empty");
        }
    }
}
