package com.gtnhrts.rts.api.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public record CommandContext(
        CommandId id,
        CommandOrigin origin,
        String actor,
        long tick,
        Map<String, String> attributes) {

    public CommandContext {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(actor, "actor");
        if (actor.isEmpty()) {
            throw new IllegalArgumentException("actor must not be empty");
        }
        attributes = copyAttributes(attributes);
    }

    private static Map<String, String> copyAttributes(Map<String, String> source) {
        Objects.requireNonNull(source, "attributes");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            copy.put(Objects.requireNonNull(entry.getKey(), "attribute key"),
                    Objects.requireNonNull(entry.getValue(), "attribute value"));
        }
        return Collections.unmodifiableMap(copy);
    }
}
