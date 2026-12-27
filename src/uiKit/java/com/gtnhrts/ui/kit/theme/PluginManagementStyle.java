package com.gtnhrts.ui.kit.theme;

/** 插件管理页在生产绘制与后续离屏场景之间共享的语义色板。 */
public final class PluginManagementStyle {
    public static final UiColor PAGE_BACKGROUND =
            UiTone.BACKGROUND.color.withAlpha(0xD8);
    public static final UiColor PANEL_BACKGROUND = UiTone.PANEL.color.withAlpha(0xEF);
    public static final UiColor PANEL_BORDER = UiTone.BORDER.color;
    public static final UiColor HEADER_BACKGROUND = UiTone.TITLE.color.withAlpha(0xEE);
    public static final UiColor SURFACE_BACKGROUND = UiTone.RAISED.color.withAlpha(0xCC);
    public static final UiColor SURFACE_BORDER = UiTone.BORDER.color;
    public static final UiColor DARK_BORDER = UiTone.SHADOW.color;
    public static final UiColor TITLE = UiTone.TEXT.color;
    public static final UiColor PRIMARY_TEXT = UiTone.TEXT.color;
    public static final UiColor MUTED_TEXT = UiTone.MUTED.color;
    public static final UiColor SECONDARY_TEXT = UiTone.SECONDARY.color;
    public static final UiColor ROW_BACKGROUND = UiTone.PANEL.color.withAlpha(0x88);
    public static final UiColor ROW_HOVER = UiTone.HOVER.color.withAlpha(0xAA);
    public static final UiColor DANGER_BACKGROUND =
            UiTone.DANGER_FILL.color.withAlpha(0xCC);
    public static final UiColor DANGER_TEXT = UiTone.DANGER.color;
    public static final UiColor INSTALL_BACKGROUND =
            UiTone.OK_FILL.color.withAlpha(0xBB);
    public static final UiColor INSTALL_HOVER = UiTone.OK_HOVER.color.withAlpha(0xCC);
    public static final UiColor INSTALL_BORDER = UiTone.OK_EDGE.color;
    public static final UiColor INSTALL_HOVER_BORDER = UiTone.OK.color;
    public static final UiColor REFRESH_BACKGROUND =
            UiTone.SELECTED.color.withAlpha(0xAA);
    public static final UiColor REFRESH_HOVER =
            UiTone.SELECTED_HOVER.color.withAlpha(0xCC);
    public static final UiColor REFRESH_SUCCESS = UiTone.OK_FILL.color.withAlpha(0xCC);
    public static final UiColor REFRESH_BORDER = UiTone.ACCENT_EDGE.color;
    public static final UiColor REFRESH_HOVER_BORDER = UiTone.ACCENT.color;
    public static final UiColor SLOT_BACKGROUND = UiTone.WELL.color.withAlpha(0x77);
    public static final UiColor SLOT_PLUGIN = UiTone.PANEL.color.withAlpha(0xAA);
    public static final UiColor SLOT_SELECTED = UiTone.SELECTED.color.withAlpha(0xCC);
    public static final UiColor SLOT_BORDER = UiTone.BORDER.color;
    public static final UiColor SLOT_HOVER_BORDER = UiTone.ACCENT.color;
    public static final UiColor SCROLL_TRACK = UiTone.SHADOW.color.withAlpha(0x66);
    public static final UiColor SCROLL_THUMB = UiTone.ACCENT_EDGE.color;

    private PluginManagementStyle() {
    }
}
