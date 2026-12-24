package com.gtnhrts.rts.api.core;

import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

public record TaskId(UUID value) {

    public TaskId {
        Objects.requireNonNull(value, "value");
    }

    public static TaskId of(UUID v) {
        return new TaskId(v);
    }

    public static TaskId parse(String text) {
        Objects.requireNonNull(text, "text");
        if (!text.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            throw new IllegalArgumentException("TaskId must be a standard 8-4-4-4-12 UUID");
        }
        return new TaskId(UUID.fromString(text));
    }

    public String canonical() {
        return value.toString().toLowerCase(Locale.ROOT);
    }
}
