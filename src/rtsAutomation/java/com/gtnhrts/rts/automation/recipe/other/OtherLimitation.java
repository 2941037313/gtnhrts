package com.gtnhrts.rts.automation.recipe.other;

import java.util.*;

public record OtherLimitation(String sourceId, String key, String scope, Map<String, Object> args) {
    public OtherLimitation {
        if (sourceId == null || sourceId.isBlank()) throw new IllegalArgumentException("sourceId required");
        if (key == null || key.isBlank()) throw new IllegalArgumentException("limitation key required");
        if (scope == null || scope.isBlank()) throw new IllegalArgumentException("limitation scope required");
        if (args == null) throw new IllegalArgumentException("args must not be null");
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : args.entrySet()) {
            String name = entry.getKey();
            Object value = entry.getValue();
            if (name == null || name.isBlank()) throw new IllegalArgumentException("arg key required");
            if (value == null || !(value instanceof String || value instanceof Integer)) {
                throw new IllegalArgumentException("limitation args allow only String/Integer");
            }
            copy.put(name, value);
        }
        args = Collections.unmodifiableMap(copy);
    }
}
