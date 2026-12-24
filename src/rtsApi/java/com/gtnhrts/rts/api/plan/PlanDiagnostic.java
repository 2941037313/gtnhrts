package com.gtnhrts.rts.api.plan;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Stable diagnostic payload using message keys and immutable ordered arguments. */
public record PlanDiagnostic(
        String code,
        PlanSeverity severity,
        String messageKey,
        Map<String, Object> args,
        int stageIndex,
        String nodeKey) {

    public PlanDiagnostic {
        Objects.requireNonNull(code, "code");
        if (code.isEmpty()) {
            throw new IllegalArgumentException("code must not be empty");
        }
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(messageKey, "messageKey");
        if (messageKey.isEmpty()) {
            throw new IllegalArgumentException("messageKey must not be empty");
        }
        args = copyArgs(args);
        if (stageIndex < -1) {
            throw new IllegalArgumentException("stageIndex must be >= -1");
        }
        Objects.requireNonNull(nodeKey, "nodeKey");
    }

    private static Map<String, Object> copyArgs(Map<String, Object> source) {
        Objects.requireNonNull(source, "args");
        LinkedHashMap<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), "arg key");
            if (key.isEmpty()) {
                throw new IllegalArgumentException("arg key must not be empty");
            }
            copy.put(key, Objects.requireNonNull(entry.getValue(), "arg value"));
        }
        return Collections.unmodifiableMap(copy);
    }
}
