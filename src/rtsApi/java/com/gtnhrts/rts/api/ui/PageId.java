package com.gtnhrts.rts.api.ui;

import java.util.Objects;

public record PageId(String value) {

    public PageId {
        Objects.requireNonNull(value, "value");
        if (value.isEmpty()) {
            throw new IllegalArgumentException("pageId must not be empty");
        }
    }
}
