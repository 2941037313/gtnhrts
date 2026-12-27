package com.gtnhrts.ui.kit.theme;

/**
 * CozyUI+ 1.11 的共用 ARGB 色值。此层不依赖 Minecraft 或平台渲染器。
 * 基准色取自 inventory、widget 和 HUD 贴图，文字和状态色按底色单独校正。
 */
public final class CozyColors {
    private CozyColors() {}

    // 覆在深色物品数量底板与禁用按钮上。
    public static final int SHADOW = 0xFF171619;
    public static final int WHITE = 0xFFFFFFFF;
    public static final int DISABLED_TEXT = 0xFFC7C4C4;

    // 选择框和滑块使用高亮按钮的薰衣草色。
    public static final int LAVENDER = 0xFFB9C6FE;
    public static final int LAVENDER_EDGE = 0xFFA2AAE9;

    // 按钮的上下渐变及阴影取自 widget/button 与 button_highlighted。
    public static final int BUTTON = 0xFF827F7E;
    public static final int BUTTON_BASE = 0xFF7C7978;
    public static final int BUTTON_SHADOW = 0xFF5C5958;
    public static final int BUTTON_HOVER = 0xFF7A7BDA;
    public static final int BUTTON_HOVER_BASE = 0xFF7870D0;
    public static final int BUTTON_INK = 0xFF0A090E;
    public static final int BUTTON_DISABLED = 0xFF343130;

    // 物品与流体的数量标记。
    public static final int TEAL = 0xFF2EE1B2;
    public static final int AMBER = 0xFFFFC479;
    public static final int RED = 0xFFFFABA1;
    public static final int AQUA = 0xFF87DED9;

    // 背包物品格与浅色窗口。深色强调文字也用于浅灰底。
    public static final int ALT_SLOT = 0xFF7F8083;
    public static final int LIGHT_BACKGROUND = 0xFFBBBCBF;
    public static final int LIGHT_PANEL = 0xFFD4D4D7;
    public static final int LIGHT_TITLE = 0xFFCACBCF;
    public static final int LIGHT_HOVER = 0xFFE5E4EE;
    public static final int LIGHT_INPUT = 0xFFF4F3F7;
    public static final int LIGHT_WELL = 0xFFB9BABE;
    public static final int LIGHT_BORDER = 0xFF777679;
    public static final int LIGHT_TEXT = 0xFF1C1B21;
    public static final int LIGHT_MUTED = 0xFF2D2B33;
    public static final int LIGHT_ACCENT = 0xFF40357A;
    public static final int LIGHT_ACCENT_HOVER = 0xFF362E65;
    public static final int LIGHT_TEAL = 0xFF002F24;
    public static final int LIGHT_AMBER = 0xFF5D3900;
    public static final int LIGHT_RED = 0xFF781D1B;

    // 浅色浮窗中的状态底色，搭配对应的深色文字。
    public static final int LIGHT_SELECTED = 0xFFCCC9EF;
    public static final int LIGHT_SELECTED_HOVER = 0xFFDDD9FA;
    public static final int LIGHT_PRESSED = 0xFFB9B4E1;
    public static final int LIGHT_SECONDARY = 0xFF302E36;
    public static final int LIGHT_DISABLED = 0xFFC5C5C9;
    public static final int LIGHT_DISABLED_TEXT = 0xFF39363E;
    public static final int LIGHT_TEAL_FILL = 0xFFB8DCD0;
    public static final int LIGHT_TEAL_HOVER = 0xFFC9F0E2;
    public static final int LIGHT_TEAL_EDGE = 0xFF327F6D;
    public static final int LIGHT_AMBER_FILL = 0xFFE4D5BC;
    public static final int LIGHT_AMBER_HOVER = 0xFFF6E7C9;
    public static final int LIGHT_RED_FILL = 0xFFE9C6C2;
    public static final int LIGHT_RED_HOVER = 0xFFF9D4D1;
    public static final int LIGHT_AQUA = 0xFF004A50;
    public static final int LIGHT_ROSE = 0xFF702447;
    public static final int LIGHT_ROSE_FILL = 0xFFE7C4D5;
}
