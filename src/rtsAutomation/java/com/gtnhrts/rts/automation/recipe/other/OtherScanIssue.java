package com.gtnhrts.rts.automation.recipe.other;

import com.gtnhrts.rts.api.plan.PlanSeverity;
import java.util.*;

public record OtherScanIssue(String sourceId, PlanSeverity severity, String messageKey,
        Map<String, Object> args) {
    public OtherScanIssue {
        if (sourceId == null || sourceId.isBlank()) throw new IllegalArgumentException("sourceId required");
        if (severity == null) throw new IllegalArgumentException("severity required");
        if (messageKey == null || messageKey.isBlank()) throw new IllegalArgumentException("messageKey required");
        if (args == null) throw new IllegalArgumentException("args must not be null");
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : args.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (key == null || key.isBlank()) throw new IllegalArgumentException("arg key required");
            if (value == null || !(value instanceof String || value instanceof Integer)) {
                throw new IllegalArgumentException("issue args allow only String/Integer");
            }
            copy.put(key, value);
        }
        args = Collections.unmodifiableMap(copy);
    }
}
