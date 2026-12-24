package com.gtnhrts.rts.api.machine;

import java.util.Objects;

/** Stable opaque station identifier. */
public record StationId(String value) {

    public StationId {
        Objects.requireNonNull(value, "value");
        if (value.isEmpty()) {
            throw new IllegalArgumentException("station id must not be empty");
        }
    }
}
