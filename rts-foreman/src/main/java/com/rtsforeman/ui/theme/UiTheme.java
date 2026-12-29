package com.rtsforeman.ui.theme;

/**
 * Colour palette for the cursor-view HUD and our own panels. Values are copied from the placeholder
 * HUD that used to live in {@code camera/CameraOverlayHandler} (deep teal glass, thin cyan border,
 * warm accent) so the migration keeps the same look. Deliberately plain mutable statics: layout and
 * style constants should stay cheap to tweak without being inlined as compile-time constants.
 */
public final class UiTheme {

    private UiTheme() {}

    /** Deep teal glass panel background. */
    public static int BG = 0xD90B2026;
    /** Slightly lighter inner panel background. */
    public static int BG_SOFT = 0xD90E2A2F;
    /** Thin cyan border. */
    public static int BORDER = 0xFF71C7D0;
    /** Primary text. */
    public static int TEXT = 0xFFE8FAFC;
    /** Secondary text. */
    public static int TEXT_DIM = 0xFFA8D8DC;
    /** Muted hint text. */
    public static int TEXT_MUTED = 0xFF9ECFD5;
    /** Warm accent (titles, highlights). */
    public static int ACCENT = 0xFFFFD489;
    /** Footer / low-emphasis text. */
    public static int TEXT_FAINT = 0xFF688F96;
    /** Hover background for clickable widgets. */
    public static int HOVER_BG = 0xE61A3A44;
    /** Cursor ring colour. */
    public static int CURSOR = 0xFFFFD489;
    /** Shadow / outline for the cursor marker. */
    public static int CURSOR_SHADOW = 0xCC0B2026;
}
