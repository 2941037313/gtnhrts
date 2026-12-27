package com.gtnhrts.ui.kit.theme;

/**
 * 独立 RTS Craft Terminal 的语义色板。
 *
 * <p>该屏幕仍由 Minecraft 容器负责槽位、配方和网络生命周期；本类只收拢原版
 * crafting table 背景上的 RTS chrome，不拥有布局或输入。按钮的公共边框与文字
 * 复用主线主题，容器各区的半透明层保留现有生产值。</p>
 */
public final class CraftTerminalStyle {
    public static final UiColor TEXT = UiTone.TEXT.color;
    public static final UiColor MUTED_TEXT = UiTone.MUTED.color;
    public static final UiColor UNEDITABLE_TEXT = UiTone.DISABLED_TEXT.color;
    public static final UiColor COUNT_TEXT = UiTone.TEXT.color;

    public static final UiColor VANILLA_TITLE_BACKGROUND =
            UiTone.TITLE.color.withAlpha(0xB0);
    public static final UiColor VANILLA_TITLE_DIVIDER = UiTone.SHADOW.color;
    public static final UiColor CRAFT_GRID_BACKGROUND =
            UiTone.RAISED.color.withAlpha(0x66);
    public static final UiColor CRAFT_GRID_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor CRAFT_GRID_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor RESULT_BACKGROUND =
            UiTone.SELECTED.color.withAlpha(0x66);
    public static final UiColor RESULT_BORDER_LIGHT = UiTone.ACCENT_EDGE.color;
    public static final UiColor RESULT_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor INVENTORY_BACKGROUND =
            UiTone.PANEL.color.withAlpha(0x44);
    public static final UiColor INVENTORY_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor INVENTORY_BORDER_DARK = UiTone.SHADOW.color;

    public static final UiColor LINK_BACKGROUND =
            UiTone.BACKGROUND.color.withAlpha(0xCC);
    public static final UiColor LINK_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor LINK_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor LINK_TITLE_BACKGROUND =
            UiTone.TITLE.color.withAlpha(0xA0);
    public static final UiColor LINK_TITLE_DIVIDER = UiTone.SHADOW.color;
    public static final UiColor IMPORT_EMPTY_BACKGROUND =
            UiTone.WELL.color.withAlpha(0x88);
    public static final UiColor IMPORT_READY_BACKGROUND =
            UiTone.OK_FILL.color.withAlpha(0xAA);
    public static final UiColor SEARCH_BACKGROUND = UiTone.INPUT.color.withAlpha(0xAA);
    public static final UiColor SEARCH_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor SEARCH_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor CLEAR_BACKGROUND = UiTone.RAISED.color.withAlpha(0xAA);
    public static final UiColor CLEAR_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor SLOT_BACKGROUND = UiTone.WELL.color.withAlpha(0xAA);
    public static final UiColor SLOT_HOVER_BACKGROUND =
            UiTone.HOVER.color.withAlpha(0xAA);
    public static final UiColor SLOT_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor SLOT_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor MINI_BUTTON_BACKGROUND =
            UiTone.RAISED.color.withAlpha(0xAA);
    public static final UiColor INPUT_BORDER_LIGHT = UiTone.EDGE.color;
    public static final UiColor INPUT_BACKGROUND = UiTone.INPUT.color;
    public static final UiColor INPUT_TEXT = UiTone.TEXT.color;
    public static final UiColor INPUT_CURSOR = UiTone.ACCENT.color;

    public static final UiColor BUTTON_BORDER_LIGHT = RtsMainlineTheme.BUTTON_BORDER_LIGHT;
    public static final UiColor BUTTON_BORDER_DARK = RtsMainlineTheme.BUTTON_BORDER_DARK;
    public static final UiColor BUTTON_TEXT = RtsMainlineTheme.BUTTON_TEXT;

    public static UiColor importBackground(boolean carriedStackPresent) {
        return carriedStackPresent ? IMPORT_READY_BACKGROUND : IMPORT_EMPTY_BACKGROUND;
    }

    public static UiColor slotBackground(boolean hovered) {
        return hovered ? SLOT_HOVER_BACKGROUND : SLOT_BACKGROUND;
    }

    private CraftTerminalStyle() {
    }
}
