package com.gtnhrts.rts.api.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public record RtsCommand(
        CommandId id,
        String name,
        Map<String, String> args,
        CommandOrigin origin,
        String actor) {

    public RtsCommand {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        // P015 /rts2 subcommands freeze hyphen support (e.g. rts2.my-cmd2); each segment still starts lower-case.
        if (!name.matches("[a-z][a-z0-9_-]*(\\.[a-z][a-z0-9_-]*)+")) {
            throw new IllegalArgumentException("name must be a lowercase <area>.<action> identifier");
        }
        args = copyArgs(args);
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(actor, "actor");
        if (actor.isEmpty()) {
            throw new IllegalArgumentException("actor must not be empty");
        }
    }

    private static Map<String, String> copyArgs(Map<String, String> source) {
        Objects.requireNonNull(source, "args");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), "arg key");
            String value = Objects.requireNonNull(entry.getValue(), "arg value");
            if (key.isEmpty() || value.isEmpty()) {
                throw new IllegalArgumentException("Command args keys and values must not be empty");
            }
            copy.put(key, value);
        }
        return Collections.unmodifiableMap(copy);
    }
}
