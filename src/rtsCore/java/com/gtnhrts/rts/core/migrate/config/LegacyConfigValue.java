package com.gtnhrts.rts.core.migrate.config;

import java.util.Objects;

/** One raw legacy key/value read from an old cfg; never persisted or echoed as a whole. */
public record LegacyConfigValue(String key, String value, String source) {
    public LegacyConfigValue {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        source = source == null ? "" : source;
        if (key.trim().isEmpty() || key.length() > 128 || value.length() > 16384) {
            throw new IllegalArgumentException("invalid legacy config value");
        }
    }
}
