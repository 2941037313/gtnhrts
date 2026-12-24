package com.gtnhrts.rts.api.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public record Instruction(
        InstructionId id,
        TaskId taskId,
        String kind,
        Map<String, String> args,
        InstructionPolicy policy) {

    public Instruction {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(kind, "kind");
        if (!kind.matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+")) {
            throw new IllegalArgumentException("kind must be a lowercase <area>.<action> identifier");
        }
        args = copyArgs(args);
        Objects.requireNonNull(policy, "policy");
    }

    private static Map<String, String> copyArgs(Map<String, String> source) {
        Objects.requireNonNull(source, "args");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), "arg key");
            String value = Objects.requireNonNull(entry.getValue(), "arg value");
            if (key.isEmpty() || value.isEmpty()) {
                throw new IllegalArgumentException("Instruction args keys and values must not be empty");
            }
            copy.put(key, value);
        }
        return Collections.unmodifiableMap(copy);
    }
}
