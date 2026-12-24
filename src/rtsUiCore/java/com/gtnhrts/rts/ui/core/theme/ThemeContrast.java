package com.gtnhrts.rts.ui.core.theme;

import com.gtnhrts.rts.api.ui.ThemeTokens;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** WCAG-style relative-luminance contrast checks for semantic token pairs. */
public final class ThemeContrast {

    public static final double TEXT_MIN_RATIO = 4.5d;
    public static final double COMPONENT_MIN_RATIO = 3.0d;

    private ThemeContrast() {
    }

    public static double ratio(int argb1, int argb2) {
        double l1 = luminance(argb1);
        double l2 = luminance(argb2);
        double lighter = Math.max(l1, l2);
        double darker = Math.min(l1, l2);
        return (lighter + 0.05d) / (darker + 0.05d);
    }

    public static boolean passes(ThemeTokens tokens) {
        return failures(tokens).isEmpty();
    }

    /**
     * Returns stable failure descriptors ({@code missing:<fg>-><bg>} or {@code low:<fg>/<bg>});
     * empty means all frozen text/background and component/background pairs meet thresholds.
     */
    public static List<String> failures(ThemeTokens tokens) {
        if (tokens == null) {
            return List.of("missing:tokens");
        }
        Map<?, ?> colors = tokens.colors();
        ArrayList<String> failures = new ArrayList<>();
        checkPairs(colors, failures, TEXT_MIN_RATIO,
                new String[] {ThemeKeys.TEXT, ThemeKeys.TEXT_MUTED},
                new String[] {ThemeKeys.BG_SCREEN, ThemeKeys.BG_PANEL, ThemeKeys.BG_PANEL_ALT});
        checkPairs(colors, failures, COMPONENT_MIN_RATIO,
                new String[] {ThemeKeys.ACCENT, ThemeKeys.DANGER, ThemeKeys.OK, ThemeKeys.WARN, ThemeKeys.FOCUS},
                new String[] {ThemeKeys.BG_PANEL, ThemeKeys.BG_SCREEN});
        return Collections.unmodifiableList(failures);
    }

    private static void checkPairs(
            Map<?, ?> colors,
            List<String> failures,
            double threshold,
            String[] foregrounds,
            String[] backgrounds) {
        for (String foreground : foregrounds) {
            Object fg = colors.get(foreground);
            if (!(fg instanceof Integer)) {
                failures.add("missing:" + foreground);
                continue;
            }
            for (String background : backgrounds) {
                Object bg = colors.get(background);
                if (!(bg instanceof Integer)) {
                    failures.add("missing:" + background);
                    continue;
                }
                double actual = ratio((Integer) fg, (Integer) bg);
                if (actual < threshold) {
                    failures.add("low:" + foreground + "/" + background);
                }
            }
        }
    }

    private static double luminance(int argb) {
        double red = linearize((argb >> 16) & 0xFF);
        double green = linearize((argb >> 8) & 0xFF);
        double blue = linearize(argb & 0xFF);
        return 0.2126d * red + 0.7152d * green + 0.0722d * blue;
    }

    private static double linearize(int channel) {
        double srgb = channel / 255.0d;
        if (srgb <= 0.03928d) {
            return srgb / 12.92d;
        }
        return Math.pow((srgb + 0.055d) / 1.055d, 2.4d);
    }
}
