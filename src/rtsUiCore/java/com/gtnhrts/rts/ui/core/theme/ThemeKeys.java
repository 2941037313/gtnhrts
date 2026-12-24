package com.gtnhrts.rts.ui.core.theme;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Frozen C07 semantic color and metric token keys. */
public final class ThemeKeys {

    public static final String BG_SCREEN = "bg.screen";
    public static final String BG_PANEL = "bg.panel";
    public static final String BG_PANEL_ALT = "bg.panelAlt";
    public static final String BORDER = "border";
    public static final String TEXT = "text";
    public static final String TEXT_MUTED = "text.muted";
    public static final String ACCENT = "accent";
    public static final String DANGER = "danger";
    public static final String OK = "ok";
    public static final String WARN = "warn";
    public static final String FOCUS = "focus";
    public static final String SCRIM = "scrim";
    public static final String MAP_REGION = "map.region";
    public static final String MAP_PATH = "map.path";

    public static final String RADIUS_SM = "radius.sm";
    public static final String RADIUS_MD = "radius.md";
    public static final String RADIUS_LG = "radius.lg";
    public static final String BORDER_WIDTH = "border.width";
    public static final String GLASS_ALPHA = "glass.alpha";
    public static final String FONT_SCALE = "font.scale";
    public static final String SPACING = "spacing";

    public static final List<String> COLOR_KEYS = List.of(
            BG_SCREEN, BG_PANEL, BG_PANEL_ALT, BORDER, TEXT, TEXT_MUTED, ACCENT,
            DANGER, OK, WARN, FOCUS, SCRIM, MAP_REGION, MAP_PATH);
    public static final List<String> METRIC_KEYS = List.of(
            RADIUS_SM, RADIUS_MD, RADIUS_LG, BORDER_WIDTH, GLASS_ALPHA, FONT_SCALE, SPACING);
    public static final List<String> REQUIRED_COLOR_KEYS = COLOR_KEYS;
    public static final List<String> REQUIRED_METRIC_KEYS = METRIC_KEYS;
    public static final List<String> REQUIRED_KEYS = concat(COLOR_KEYS, METRIC_KEYS);
    public static final Set<String> COLOR_KEY_SET =
            Collections.unmodifiableSet(new LinkedHashSet<>(COLOR_KEYS));
    public static final Set<String> METRIC_KEY_SET =
            Collections.unmodifiableSet(new LinkedHashSet<>(METRIC_KEYS));
    public static final Set<String> REQUIRED_KEY_SET =
            Collections.unmodifiableSet(new LinkedHashSet<>(REQUIRED_KEYS));

    private ThemeKeys() {
    }

    private static List<String> concat(List<String> first, List<String> second) {
        ArrayList<String> all = new ArrayList<>(first.size() + second.size());
        all.addAll(first);
        all.addAll(second);
        return Collections.unmodifiableList(all);
    }
}
