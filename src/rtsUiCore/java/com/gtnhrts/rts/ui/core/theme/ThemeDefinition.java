package com.gtnhrts.rts.ui.core.theme;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Theme definition; colors/metrics may be partial overrides. Raw entry values are retained
 * so {@link ThemeResolver} can diagnose invalid runtime types instead of crashing at construction.
 */
public record ThemeDefinition(
        String id,
        String nameKey,
        boolean dark,
        Map<String, Integer> colors,
        Map<String, Double> metrics,
        boolean glass,
        boolean animation) {

    @SuppressWarnings({"rawtypes", "unchecked"})
    public ThemeDefinition {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(nameKey, "nameKey");
        Objects.requireNonNull(colors, "colors");
        Objects.requireNonNull(metrics, "metrics");
        LinkedHashMap<String, Object> colorCopy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) colors).entrySet()) {
            String key = Objects.requireNonNull((String) entry.getKey(), "color key");
            colorCopy.put(key, Objects.requireNonNull(entry.getValue(), "color value"));
        }
        LinkedHashMap<String, Object> metricCopy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) metrics).entrySet()) {
            String key = Objects.requireNonNull((String) entry.getKey(), "metric key");
            metricCopy.put(key, Objects.requireNonNull(entry.getValue(), "metric value"));
        }
        colors = (Map) Collections.unmodifiableMap(colorCopy);
        metrics = (Map) Collections.unmodifiableMap(metricCopy);
    }
}
