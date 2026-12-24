package com.gtnhrts.rts.api.data;

import java.util.Objects;

/** Strict codec failure with a stable payload field path. */
public final class DataCodecException extends RuntimeException {

    private static final long serialVersionUID = 1L;
    private final String fieldPath;

    public DataCodecException(String fieldPath, String message) {
        super(Objects.requireNonNull(message, "message"));
        this.fieldPath = Objects.requireNonNull(fieldPath, "fieldPath");
    }

    public String fieldPath() {
        return fieldPath;
    }
}
