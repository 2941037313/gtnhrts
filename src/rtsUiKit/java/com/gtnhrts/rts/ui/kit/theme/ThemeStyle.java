package com.gtnhrts.rts.ui.kit.theme;

import com.gtnhrts.rts.api.ui.ThemeTokens;
import com.gtnhrts.rts.ui.core.theme.DefaultThemes;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.core.theme.ThemeResolver;
import java.util.Map;
import java.util.Objects;

/**
 * Read-only style view consumed by UI controls/painters. Missing or invalid tokens in an
 * externally supplied ThemeTokens snapshot fall back to the built-in default theme.
 */
public final class ThemeStyle {

    private final ThemeTokens tokens;
    private final GlassSpec glass;
    private final MotionSpec motion;

    private ThemeStyle(ThemeTokens normalized) {
        this.tokens = normalized;
        Map<String, Integer> colors = normalized.colors();
        Map<String, Double> metrics = normalized.metrics();
        this.glass = new GlassSpec(
                normalized.glass(),
                normalized.glass() ? metrics.get(ThemeKeys.GLASS_ALPHA) : 1.0d,
                colors.get(ThemeKeys.BG_PANEL),
                colors.get(ThemeKeys.BORDER),
                metrics.get(ThemeKeys.BORDER_WIDTH),
                metrics.get(ThemeKeys.RADIUS_MD));
        this.motion = MotionSpec.of(normalized);
    }

    public static ThemeStyle of(ThemeTokens tokens) {
        return new ThemeStyle(ThemeResolver.normalize(tokens));
    }

    public String id() {
        return tokens.id();
    }

    public boolean dark() {
        return tokens.dark();
    }

    public Map<String, Integer> colors() {
        return tokens.colors();
    }

    public Map<String, Double> metrics() {
        return tokens.metrics();
    }

    public int argb(String key) {
        Objects.requireNonNull(key, "key");
        Integer value = tokens.colors().get(key);
        if (value != null) {
            return value;
        }
        Map<String, Integer> defaults = DefaultThemes.defaultTokens().colors();
        Integer fallback = defaults.get(key);
        return fallback != null ? fallback : defaults.get(ThemeKeys.BG_PANEL);
    }

    public double metric(String key) {
        Objects.requireNonNull(key, "key");
        Double value = tokens.metrics().get(key);
        if (value != null) {
            return value;
        }
        Double fallback = DefaultThemes.defaultTokens().metrics().get(key);
        return fallback != null ? fallback : 1.0d;
    }

    public GlassSpec glass() {
        return glass;
    }

    public MotionSpec motion() {
        return motion;
    }
}
