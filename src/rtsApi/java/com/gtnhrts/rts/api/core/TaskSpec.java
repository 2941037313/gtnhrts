package com.gtnhrts.rts.api.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public record TaskSpec(TaskKind kind, String titleKey, TaskId parent, Map<String, String> params) {

    public TaskSpec {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(titleKey, "titleKey");
        if (!titleKey.startsWith("rts.") || titleKey.length() == 4
                || titleKey.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("titleKey must be a non-empty rts.* key");
        }
        params = copyParams(params);
    }

    private static Map<String, String> copyParams(Map<String, String> source) {
        Objects.requireNonNull(source, "params");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), "param key");
            String value = Objects.requireNonNull(entry.getValue(), "param value");
            if (key.isEmpty() || value.isEmpty()) {
                throw new IllegalArgumentException("Task params keys and values must not be empty");
            }
            copy.put(key, value);
        }
        return Collections.unmodifiableMap(copy);
    }
}
