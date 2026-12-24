package com.gtnhrts.rts.api.core;

import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

public record InstructionId(UUID value) {

    public InstructionId {
        Objects.requireNonNull(value, "value");
    }

    public static InstructionId of(UUID v) {
        return new InstructionId(v);
    }

    public static InstructionId parse(String text) {
        Objects.requireNonNull(text, "text");
        if (!text.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            throw new IllegalArgumentException("InstructionId must be a standard 8-4-4-4-12 UUID");
        }
        return new InstructionId(UUID.fromString(text));
    }

    public String canonical() {
        return value.toString().toLowerCase(Locale.ROOT);
    }
}
