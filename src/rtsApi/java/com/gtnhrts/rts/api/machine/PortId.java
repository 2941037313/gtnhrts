package com.gtnhrts.rts.api.machine;

import java.util.Objects;

/** Stable opaque port identifier. */
public record PortId(String value) {

    public PortId {
        Objects.requireNonNull(value, "value");
        if (value.isEmpty()) {
            throw new IllegalArgumentException("port id must not be empty");
        }
    }
}
