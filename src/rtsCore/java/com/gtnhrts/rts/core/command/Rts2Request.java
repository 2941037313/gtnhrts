package com.gtnhrts.rts.core.command;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Immutable parsed {@code /rts2} request: canonical command name {@code rts2.<sub>} plus options. */
public record Rts2Request(String name, Map<String, String> args) {

    public Rts2Request {
        Objects.requireNonNull(name, "name");
        if (name.isEmpty()) {
            throw new IllegalArgumentException("name must not be empty");
        }
        Objects.requireNonNull(args, "args");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : args.entrySet()) {
            copy.put(Objects.requireNonNull(entry.getKey(), "arg key"),
                    Objects.requireNonNull(entry.getValue(), "arg value"));
        }
        args = Collections.unmodifiableMap(copy);
    }
}
