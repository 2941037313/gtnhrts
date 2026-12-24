package com.gtnhrts.rts.api.config;

import java.util.Map;
import java.util.Objects;

public record ConfigSnapshot(long revision, Map<String, Object> values) {

    public ConfigSnapshot {
        if (revision < 0L) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        values = Map.copyOf(Objects.requireNonNull(values, "values"));
    }
}
