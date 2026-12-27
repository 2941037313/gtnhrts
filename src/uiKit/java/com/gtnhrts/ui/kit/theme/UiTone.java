package com.gtnhrts.ui.kit.theme;

import java.util.Objects;
import java.util.function.ToIntFunction;

/**
 * Stable semantic colors for widgets that may outlive a pack change. The standalone
 * renderer uses the default pack until its host supplies the selected palette.
 */
public enum UiTone {
    BACKGROUND(ForgePalette.BACKGROUND, CozyColors.LIGHT_BACKGROUND, ClassicColors.BACKGROUND),
    TITLE(ForgePalette.TITLE, CozyColors.LIGHT_TITLE, ClassicColors.TITLE),
    PANEL(ForgePalette.PANEL, CozyColors.LIGHT_PANEL, ClassicColors.PANEL),
    RAISED(ForgePalette.RAISED, CozyColors.LIGHT_PANEL, ClassicColors.RAISED),
    INPUT(ForgePalette.INPUT, CozyColors.LIGHT_INPUT, ClassicColors.INPUT),
    FOCUSED_INPUT(ForgePalette.SHADOW, CozyColors.WHITE, ClassicColors.WELL),
    WELL(ForgePalette.WELL, CozyColors.LIGHT_WELL, ClassicColors.WELL),
    HOVER(ForgePalette.HOVER, CozyColors.LIGHT_HOVER, ClassicColors.HOVER),
    BORDER(ForgePalette.BORDER, CozyColors.LIGHT_BORDER, ClassicColors.BORDER),
    SHADOW(ForgePalette.SHADOW, CozyColors.BUTTON_SHADOW, ClassicColors.SHADOW),
    EDGE(ForgePalette.EDGE, CozyColors.WHITE, ClassicColors.EDGE),
    DISABLED(ForgePalette.BUTTON_DISABLED, CozyColors.LIGHT_DISABLED, ClassicColors.INPUT),
    TEXT(ForgePalette.TEXT, CozyColors.LIGHT_TEXT, ClassicColors.TEXT),
    SECONDARY(ForgePalette.SECONDARY, CozyColors.LIGHT_SECONDARY, ClassicColors.SECONDARY),
    MUTED(ForgePalette.MUTED, CozyColors.LIGHT_MUTED, ClassicColors.MUTED),
    DISABLED_TEXT(ForgePalette.DISABLED_TEXT, CozyColors.LIGHT_DISABLED_TEXT, ClassicColors.DISABLED_TEXT),
    ACCENT(ForgePalette.GOLD, CozyColors.LIGHT_ACCENT, ClassicColors.ACCENT),
    ACCENT_EDGE(ForgePalette.GOLD_EDGE, CozyColors.LIGHT_ACCENT_HOVER, ClassicColors.ACCENT_HOVER),
    ACCENT_FILL(ForgePalette.BUTTON_HOVER_SHADOW, CozyColors.BUTTON_HOVER_BASE, ClassicColors.ACCENT_FILL),
    SELECTED(ForgePalette.SELECTED, CozyColors.LIGHT_SELECTED, ClassicColors.SELECTED),
    SELECTED_HOVER(ForgePalette.SELECTED_HOVER, CozyColors.LIGHT_SELECTED_HOVER, ClassicColors.SELECTED_HOVER),
    PRESSED(ForgePalette.PRESSED, CozyColors.LIGHT_PRESSED, ClassicColors.PRESSED),
    OK(ForgePalette.TEAL, CozyColors.LIGHT_TEAL, ClassicColors.OK),
    OK_FILL(ForgePalette.TEAL_FILL, CozyColors.LIGHT_TEAL_FILL, ClassicColors.OK_FILL),
    OK_HOVER(ForgePalette.TEAL_HOVER, CozyColors.LIGHT_TEAL_HOVER, ClassicColors.OK_HOVER),
    OK_EDGE(ForgePalette.TEAL_EDGE, CozyColors.LIGHT_TEAL_EDGE, ClassicColors.OK_EDGE),
    WARN(ForgePalette.AMBER, CozyColors.LIGHT_AMBER, ClassicColors.WARN),
    WARN_FILL(ForgePalette.AMBER_FILL, CozyColors.LIGHT_AMBER_FILL, ClassicColors.WARN_FILL),
    WARN_HOVER(ForgePalette.AMBER_HOVER, CozyColors.LIGHT_AMBER_HOVER, ClassicColors.WARN_HOVER),
    DANGER(ForgePalette.RED, CozyColors.LIGHT_RED, ClassicColors.DANGER),
    DANGER_FILL(ForgePalette.RED_FILL, CozyColors.LIGHT_RED_FILL, ClassicColors.DANGER_FILL),
    DANGER_HOVER(ForgePalette.RED_HOVER, CozyColors.LIGHT_RED_HOVER, ClassicColors.DANGER_HOVER),
    EXTRACT(ForgePalette.ROSE, CozyColors.LIGHT_ROSE, ClassicColors.EXTRACT),
    EXTRACT_FILL(ForgePalette.ROSE_FILL, CozyColors.LIGHT_ROSE_FILL, ClassicColors.EXTRACT_FILL),
    INFO(ForgePalette.AQUA, CozyColors.LIGHT_AQUA, ClassicColors.INFO),
    // The numeric overlay sits on a dark plate over an item sprite in every style.
    COUNT_PLATE(ForgePalette.SHADOW, CozyColors.SHADOW, ClassicColors.SHADOW),
    COUNT(ForgePalette.TEXT, CozyColors.WHITE, ClassicColors.TEXT),
    COUNT_OK(ForgePalette.TEAL, CozyColors.TEAL, ClassicColors.OK),
    COUNT_WARN(ForgePalette.AMBER, CozyColors.AMBER, ClassicColors.WARN),
    COUNT_DANGER(ForgePalette.RED, CozyColors.RED, ClassicColors.DANGER),
    COUNT_FLUID(ForgePalette.AQUA, CozyColors.AQUA, ClassicColors.INFO),
    WHITE(ForgePalette.WHITE, CozyColors.WHITE, ForgePalette.WHITE);

    private static volatile ToIntFunction<UiTone> resolver = UiTone::classic;

    public final UiColor color;
    private final int iron;
    private final int cozy;
    private final int classic;

    UiTone(int iron, int cozy, int classic) {
        this.iron = iron;
        this.cozy = cozy;
        this.classic = classic;
        this.color = new UiColor(this);
    }

    public int stoneborn() { return iron; }
    public int cozy() { return cozy; }
    public int classic() { return classic; }

    public static void setResolver(ToIntFunction<UiTone> source) {
        resolver = Objects.requireNonNull(source);
    }

    int resolve() {
        return resolver.applyAsInt(this);
    }
}
