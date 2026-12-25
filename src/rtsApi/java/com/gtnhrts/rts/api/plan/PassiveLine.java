package com.gtnhrts.rts.api.plan;

import java.util.List;
import java.util.Objects;

/** C05 passive line; predictable is always false and never supplies stock. */
public record PassiveLine(String lineId, String recipeRef, List<String> outputKeys, boolean predictable) {
    public PassiveLine {
        requireText(lineId, "lineId");
        requireText(recipeRef, "recipeRef");
        outputKeys = List.copyOf(Objects.requireNonNull(outputKeys, "outputKeys"));
        if (predictable) {
            throw new IllegalArgumentException("passive lines are never predictable");
        }
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
