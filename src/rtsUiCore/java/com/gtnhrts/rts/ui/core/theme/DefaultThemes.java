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

    /** 0.2.0.5 palettes, in C07 semantic order. These are local display choices, not config writes. */
    public static ThemeTokens nextCommander(String id) {
        return switch (id) {
            case "classic" -> new ThemeTokens("stoneborn", true, colors(
                    0xFF211C19, 0xFF30231D, 0xFF422D1B, 0xFF85623D, 0xFFF8E4BE, 0xFFDEBF91, 0xFFF0BD65,
                    0xFFFFB291, 0xFFA3DEAE, 0xFFFFCA75, 0xFFFFDA90, 0x99130D08, 0x66F0BD65, 0xFFA5DAD6), METRICS, true, true);
            case "stoneborn" -> new ThemeTokens("cozy", false, colors(
                    0xFFBBBCBF, 0xFFD4D4D7, 0xFFE5E4EE, 0xFF777679, 0xFF1C1B21, 0xFF2D2B33, 0xFF40357A,
                    0xFF781D1B, 0xFF002F24, 0xFF5D3900, 0xFF362E65, 0x66171619, 0x6640357A, 0xFF40357A), METRICS, true, true);
            case "cozy" -> commander(false);
            default -> commander(true);
        };
    }

    public static ThemeTokens commander(boolean dark) {
        var palette = dark ? colors(
                0xFF171B22, 0xFF232933, 0xFF2B323E, 0xFF394352, 0xFFE4E9EF, 0xFF98A3AF, 0xFF4AA3F0,
                0xFFF18C7D, 0xFF3FD08B, 0xFFFFB240, 0xFF63B0F4, 0x990C0F14, 0x664AA3F0, 0xFF79CFE3)
                : colors(0xFFEEF1F5, 0xFFFAFBFD, 0xFFE3EFFC, 0xFFBFCBDA, 0xFF1B2736, 0xFF516174, 0xFF0863AF,
                0xFFA02D24, 0xFF066740, 0xFF814300, 0xFF07589F, 0x660C0F14, 0x660863AF, 0xFF006E92);
        return new ThemeTokens(dark ? "classic" : "clear", dark, palette, METRICS, true, true);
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
