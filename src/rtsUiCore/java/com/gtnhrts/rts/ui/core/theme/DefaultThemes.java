package com.gtnhrts.rts.ui.core.theme;

import com.gtnhrts.rts.api.ui.ThemeTokens;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Built-in complete dark ({@code default}) and light ({@code light}) themes. */
public final class DefaultThemes {

    public static final String DEFAULT_ID = "default";
    public static final String LIGHT_ID = "light";

    private static final Map<String, Integer> DEFAULT_COLORS = colors(
            0xFF10141A, 0xFF171C24, 0xFF1F2630, 0xFF2E3846, 0xFFE6EDF5, 0xFF9AA7B8, 0xFF4FA3FF,
            0xFFFF5C6C, 0xFF46C98B, 0xFFF2B84B, 0xFF9CCBFF, 0x99070A0F, 0x664FA3FF, 0xFF7AD1FF);
    private static final Map<String, Integer> LIGHT_COLORS = colors(
            0xFFF3F5F8, 0xFFFFFFFF, 0xFFEEF2F6, 0xFFC9D2DC, 0xFF1A1F27, 0xFF5A6675, 0xFF1F6FD0,
            0xFFC62836, 0xFF1E8E5A, 0xFFA66300, 0xFF1F6FD0, 0x66000000, 0x664FA3FF, 0xFF1F6FD0);
    private static final Map<String, Double> METRICS = metrics(
            2.0d, 4.0d, 8.0d, 1.0d, 0.82d, 1.0d, 4.0d);

    private static final ThemeTokens DEFAULT_TOKENS =
            new ThemeTokens(DEFAULT_ID, true, DEFAULT_COLORS, METRICS, true, true);
    private static final ThemeTokens LIGHT_TOKENS =
            new ThemeTokens(LIGHT_ID, false, LIGHT_COLORS, METRICS, true, true);
    private static final ThemeDefinition DEFAULT_DEFINITION = new ThemeDefinition(
            DEFAULT_ID, "rts.ui.theme.default.name", true, DEFAULT_COLORS, METRICS, true, true);
    private static final ThemeDefinition LIGHT_DEFINITION = new ThemeDefinition(
            LIGHT_ID, "rts.ui.theme.light.name", false, LIGHT_COLORS, METRICS, true, true);

    private DefaultThemes() {
    }

    public static ThemeTokens defaultTokens() {
        return DEFAULT_TOKENS;
    }

    public static ThemeTokens lightTokens() {
        return LIGHT_TOKENS;
    }

    public static ThemeDefinition defaultDefinition() {
        return DEFAULT_DEFINITION;
    }

    public static ThemeDefinition lightDefinition() {
        return LIGHT_DEFINITION;
    }

    public static boolean isBuiltIn(String id) {
        return DEFAULT_ID.equals(id) || LIGHT_ID.equals(id);
    }

    private static Map<String, Integer> colors(int... argb) {
        if (argb.length != ThemeKeys.COLOR_KEYS.size()) {
            throw new IllegalStateException("Color palette does not match frozen token keys");
        }
        LinkedHashMap<String, Integer> map = new LinkedHashMap<>();
        for (int i = 0; i < argb.length; i++) {
            map.put(ThemeKeys.COLOR_KEYS.get(i), argb[i]);
        }
        return Collections.unmodifiableMap(map);
    }

    private static Map<String, Double> metrics(double... values) {
        if (values.length != ThemeKeys.METRIC_KEYS.size()) {
            throw new IllegalStateException("Metric palette does not match frozen token keys");
        }
        LinkedHashMap<String, Double> map = new LinkedHashMap<>();
        for (int i = 0; i < values.length; i++) {
            map.put(ThemeKeys.METRIC_KEYS.get(i), values[i]);
        }
        return Collections.unmodifiableMap(map);
    }
}
