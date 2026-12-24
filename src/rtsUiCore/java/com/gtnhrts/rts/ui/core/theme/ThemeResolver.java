package com.gtnhrts.rts.ui.core.theme;

import com.gtnhrts.rts.api.ui.ThemeTokens;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Pure theme resolution: partial overrides, per-key fallback, range checks and contrast gate. */
public final class ThemeResolver {

    public static final String ERROR_CODE = "RTS-UI-005";
    public static final String FALLBACK_MESSAGE_KEY = "rts.ui.theme.fallback";
    public static final String CONTRAST_LOW_MESSAGE_KEY = "rts.ui.theme.contrastLow";

    private ThemeResolver() {
    }

    /**
     * Resolves {@code definition} over {@code base} (default theme when null). Missing or invalid
     * entries fall back per key; unknown keys are ignored; low contrast rejects the whole theme.
     */
    public static ThemeResolution resolve(ThemeTokens base, ThemeDefinition definition) {
        Objects.requireNonNull(definition, "definition");
        ThemeTokens baseline = normalize(base);
        LinkedHashMap<String, Integer> colors = new LinkedHashMap<>(baseline.colors());
        LinkedHashMap<String, Double> metrics = new LinkedHashMap<>(baseline.metrics());
        LinkedHashSet<String> filled = new LinkedHashSet<>();
        Map<?, ?> suppliedColors = definition.colors();
        Map<?, ?> suppliedMetrics = definition.metrics();

        for (String key : ThemeKeys.COLOR_KEYS) {
            if (!suppliedColors.containsKey(key)) {
                filled.add(key);
                continue;
            }
            Object raw = suppliedColors.get(key);
            if (raw instanceof Integer) {
                colors.put(key, (Integer) raw);
            } else {
                filled.add(key);
            }
        }
        for (Object rawKey : suppliedColors.keySet()) {
            String key = (String) rawKey;
            if (!ThemeKeys.COLOR_KEY_SET.contains(key)) {
                filled.add(key);
            }
        }
        for (String key : ThemeKeys.METRIC_KEYS) {
            if (!suppliedMetrics.containsKey(key)) {
                filled.add(key);
                continue;
            }
            Double valid = validMetric(key, suppliedMetrics.get(key));
            if (valid == null) {
                filled.add(key);
            } else {
                metrics.put(key, valid);
            }
        }
        for (Object rawKey : suppliedMetrics.keySet()) {
            String key = (String) rawKey;
            if (!ThemeKeys.METRIC_KEY_SET.contains(key)) {
                filled.add(key);
            }
        }

        ThemeTokens candidate = new ThemeTokens(
                definition.id(), definition.dark(), colors, metrics,
                definition.glass(), definition.animation());
        List<String> filledKeys = List.copyOf(new ArrayList<>(filled));
        if (!ThemeContrast.passes(candidate)) {
            return new ThemeResolution(
                    DefaultThemes.defaultTokens(), false, ERROR_CODE,
                    CONTRAST_LOW_MESSAGE_KEY, filledKeys);
        }
        if (!filledKeys.isEmpty()) {
            return new ThemeResolution(candidate, true, ERROR_CODE, FALLBACK_MESSAGE_KEY, filledKeys);
        }
        return new ThemeResolution(candidate, true, "", "", Collections.emptyList());
    }

    /**
     * Completes and sanitizes arbitrary tokens against the built-in default palette without
     * throwing: missing or wrongly typed colors and missing/NaN/infinite/out-of-range metrics use
     * defaults. Unknown keys are dropped. The returned tokens are immutable.
     */
    public static ThemeTokens normalize(ThemeTokens tokens) {
        ThemeTokens defaults = DefaultThemes.defaultTokens();
        if (tokens == null) {
            return defaults;
        }
        Map<?, ?> rawColors = tokens.colors();
        Map<?, ?> rawMetrics = tokens.metrics();
        LinkedHashMap<String, Integer> colors = new LinkedHashMap<>();
        for (String key : ThemeKeys.COLOR_KEYS) {
            Object raw = rawColors.get(key);
            colors.put(key, raw instanceof Integer ? (Integer) raw : defaults.colors().get(key));
        }
        LinkedHashMap<String, Double> metrics = new LinkedHashMap<>();
        for (String key : ThemeKeys.METRIC_KEYS) {
            Double valid = validMetric(key, rawMetrics.get(key));
            metrics.put(key, valid != null ? valid : defaults.metrics().get(key));
        }
        String id = tokens.id() != null ? tokens.id() : defaults.id();
        return new ThemeTokens(id, tokens.dark(), colors, metrics, tokens.glass(), tokens.animation());
    }

    private static Double validMetric(String key, Object raw) {
        if (!(raw instanceof Double)) {
            return null;
        }
        double value = (Double) raw;
        if (!Double.isFinite(value)) {
            return null;
        }
        if (ThemeKeys.GLASS_ALPHA.equals(key)) {
            return value >= 0.0d && value <= 1.0d ? value : null;
        }
        if (ThemeKeys.FONT_SCALE.equals(key)) {
            return value >= 0.5d && value <= 2.0d ? value : null;
        }
        return value >= 0.0d && value <= 64.0d ? value : null;
    }
}
