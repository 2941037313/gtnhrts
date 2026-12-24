package com.gtnhrts.rts.api.module;

import java.util.Objects;

public record ModuleId(String value) {

    public ModuleId {
        Objects.requireNonNull(value, "value");
        if (value.trim().isEmpty()) {
            throw new IllegalArgumentException("module id must not be empty");
        }
    }
}
