package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.plan.PlanSeverity;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public record VanillaScanIssue(PlanSeverity severity, String messageKey, Map<String, Object> args) {
    public VanillaScanIssue {
        Objects.requireNonNull(severity, "severity");
        if (messageKey == null || messageKey.isBlank()) throw new IllegalArgumentException("messageKey required");
        Objects.requireNonNull(args, "args");
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : args.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), "arg key");
            Object value = Objects.requireNonNull(entry.getValue(), "arg value");
            if (key.isBlank()) throw new IllegalArgumentException("blank arg key");
            if (!(value instanceof String || value instanceof Integer)) {
                throw new IllegalArgumentException("issue args allow only String/Integer");
            }
            copy.put(key, value);
        }
        args = Map.copyOf(copy);
    }
}
