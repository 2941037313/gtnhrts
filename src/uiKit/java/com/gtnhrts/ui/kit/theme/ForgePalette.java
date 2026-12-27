package com.gtnhrts.ui.kit.theme;

/**
 * ARGB colors shared by the Minecraft and standalone UI renderers.
 * STONEBORN title art supplies the brass (#B7822A) and chestnut (#1F1008).
 * Text and status colors use brighter shades so they remain readable on textured backgrounds.
 */
public final class ForgePalette {
    private ForgePalette() {}

    public static final int CANVAS = 0xFF1C0F09;
    public static final int BACKGROUND = 0xFF211C19;
    public static final int TITLE = 0xFF1F1008;
    public static final int PANEL = 0xFF30231D;
    public static final int RAISED = 0xFF392B20;
    public static final int HOVER = 0xFF422D1B;
    public static final int INPUT = 0xFF190F0A;
    public static final int WELL = 0xFF1B1513;
    public static final int SHADOW = 0xFF130D08;
    public static final int BORDER = 0xFF85623D;
    public static final int EDGE = 0xFFC59450;
    public static final int WHITE = 0xFFFFFFFF;
    public static final int TEXT = 0xFFF8E4BE;
    public static final int SECONDARY = 0xFFF2D8A8;
    public static final int MUTED = 0xFFDEBF91;
    public static final int DISABLED_TEXT = 0xFFBC9F79;

    // Frame metal and selection.
    public static final int BRASS = 0xFFB7822A;
    public static final int BRONZE = 0xFF865324;
    public static final int METAL = 0xFF4F473C;
    public static final int METAL_EDGE = 0xFF675D4E;
    public static final int METAL_SHADOW = 0xFF151310;
    public static final int GOLD = 0xFFF0BD65;
    public static final int GOLD_HOVER = 0xFFFFDA90;
    public static final int GOLD_EDGE = 0xFFD79B3A;
    public static final int SELECTED = 0xFF462D17;
    public static final int SELECTED_HOVER = 0xFF4F341D;
    public static final int PRESSED = 0xFF352111;

    // Buttons have dark faces and warm text, solid gold badges have dark text.
    public static final int BUTTON = 0xFF37322A;
    public static final int BUTTON_BASE = 0xFF221E19;
    public static final int BUTTON_EDGE = BRASS;
    public static final int BUTTON_SHADOW = TITLE;
    public static final int BUTTON_HOVER = 0xFF56381F;
    public static final int BUTTON_HOVER_BASE = 0xFF402816;
    public static final int BUTTON_HOVER_SHADOW = BRONZE;
    public static final int BUTTON_INK = TEXT;
    public static final int BUTTON_DISABLED = METAL_SHADOW;
    public static final int ON_GOLD = 0xFF160E09;

    // Functional colors stay distinct from the gold selection border.
    public static final int TEAL = 0xFFA3DEAE;
    public static final int TEAL_FILL = 0xFF1C3C31;
    public static final int TEAL_HOVER = 0xFF254C3A;
    public static final int TEAL_EDGE = 0xFF83B88C;
    public static final int AMBER = 0xFFFFCA75;
    public static final int AMBER_FILL = 0xFF493018;
    public static final int AMBER_HOVER = 0xFF583A1B;
    public static final int RED = 0xFFFFB291;
    public static final int RED_FILL = 0xFF582D23;
    public static final int RED_HOVER = 0xFF67372A;
    public static final int DANGER_BUTTON = 0xFF863524;
    public static final int AQUA = 0xFFA5DAD6;
    public static final int ROSE = 0xFFF4B397;
    public static final int ROSE_FILL = 0xFF4B3025;

    // STONEBORN 1.7.10 inventory and widget interiors.
    public static final int SLOT = 0xFF37322A;
    public static final int ALT_SLOT = 0xFF352218;
}
