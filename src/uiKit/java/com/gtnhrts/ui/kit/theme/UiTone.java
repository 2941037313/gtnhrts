package com.gtnhrts.ui.kit.theme;

import java.util.Objects;
import java.util.function.ToIntFunction;

/**
 * Stable semantic colors for widgets that may outlive a pack change. The standalone
 * renderer uses the default pack until its host supplies the selected palette.
 */
public enum UiTone {
    BACKGROUND(ForgePalette.BACKGROUND, CozyColors.LIGHT_BACKGROUND),
    TITLE(ForgePalette.TITLE, CozyColors.LIGHT_TITLE),
    PANEL(ForgePalette.PANEL, CozyColors.LIGHT_PANEL),
    RAISED(ForgePalette.RAISED, CozyColors.LIGHT_PANEL),
    INPUT(ForgePalette.INPUT, CozyColors.LIGHT_INPUT),
    FOCUSED_INPUT(ForgePalette.SHADOW, CozyColors.WHITE),
    WELL(ForgePalette.WELL, CozyColors.LIGHT_WELL),
    HOVER(ForgePalette.HOVER, CozyColors.LIGHT_HOVER),
    BORDER(ForgePalette.BORDER, CozyColors.LIGHT_BORDER),
    SHADOW(ForgePalette.SHADOW, CozyColors.BUTTON_SHADOW),
    EDGE(ForgePalette.EDGE, CozyColors.WHITE),
    DISABLED(ForgePalette.BUTTON_DISABLED, CozyColors.LIGHT_DISABLED),
    TEXT(ForgePalette.TEXT, CozyColors.LIGHT_TEXT),
    SECONDARY(ForgePalette.SECONDARY, CozyColors.LIGHT_SECONDARY),
    MUTED(ForgePalette.MUTED, CozyColors.LIGHT_MUTED),
    DISABLED_TEXT(ForgePalette.DISABLED_TEXT, CozyColors.LIGHT_DISABLED_TEXT),
    ACCENT(ForgePalette.GOLD, CozyColors.LIGHT_ACCENT),
    ACCENT_EDGE(ForgePalette.GOLD_EDGE, CozyColors.LIGHT_ACCENT_HOVER),
    ACCENT_FILL(ForgePalette.BUTTON_HOVER_SHADOW, CozyColors.BUTTON_HOVER_BASE),
    SELECTED(ForgePalette.SELECTED, CozyColors.LIGHT_SELECTED),
    SELECTED_HOVER(ForgePalette.SELECTED_HOVER, CozyColors.LIGHT_SELECTED_HOVER),
    PRESSED(ForgePalette.PRESSED, CozyColors.LIGHT_PRESSED),
    OK(ForgePalette.TEAL, CozyColors.LIGHT_TEAL),
    OK_FILL(ForgePalette.TEAL_FILL, CozyColors.LIGHT_TEAL_FILL),
    OK_HOVER(ForgePalette.TEAL_HOVER, CozyColors.LIGHT_TEAL_HOVER),
    OK_EDGE(ForgePalette.TEAL_EDGE, CozyColors.LIGHT_TEAL_EDGE),
    WARN(ForgePalette.AMBER, CozyColors.LIGHT_AMBER),
    WARN_FILL(ForgePalette.AMBER_FILL, CozyColors.LIGHT_AMBER_FILL),
    WARN_HOVER(ForgePalette.AMBER_HOVER, CozyColors.LIGHT_AMBER_HOVER),
    DANGER(ForgePalette.RED, CozyColors.LIGHT_RED),
    DANGER_FILL(ForgePalette.RED_FILL, CozyColors.LIGHT_RED_FILL),
    DANGER_HOVER(ForgePalette.RED_HOVER, CozyColors.LIGHT_RED_HOVER),
    EXTRACT(ForgePalette.ROSE, CozyColors.LIGHT_ROSE),
    EXTRACT_FILL(ForgePalette.ROSE_FILL, CozyColors.LIGHT_ROSE_FILL),
    INFO(ForgePalette.AQUA, CozyColors.LIGHT_AQUA),
    // The numeric overlay sits on a dark plate over an item sprite in either style.
    COUNT_PLATE(ForgePalette.SHADOW, CozyColors.SHADOW),
    COUNT(ForgePalette.TEXT, CozyColors.WHITE),
    COUNT_OK(ForgePalette.TEAL, CozyColors.TEAL),
    COUNT_WARN(ForgePalette.AMBER, CozyColors.AMBER),
    COUNT_DANGER(ForgePalette.RED, CozyColors.RED),
    COUNT_FLUID(ForgePalette.AQUA, CozyColors.AQUA),
    WHITE(ForgePalette.WHITE, CozyColors.WHITE);

    private static volatile ToIntFunction<UiTone> resolver = UiTone::stoneborn;

    public final UiColor color;
    private final int iron;
    private final int cozy;

    UiTone(int iron, int cozy) {
        this.iron = iron;
        this.cozy = cozy;
        this.color = new UiColor(this);
    }

    public int stoneborn() { return iron; }
    public int cozy() { return cozy; }

    public static void setResolver(ToIntFunction<UiTone> source) {
        resolver = Objects.requireNonNull(source);
    }

    int resolve() {
        return resolver.applyAsInt(this);
    }
}
