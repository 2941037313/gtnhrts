package com.gtnhrts.ui.kit.theme;

/** 漏斗缓存按钮、面板、行与物品槽的共享语义色板。 */
public final class FunnelBufferStyle {
    public static final UiColor TOGGLE_VISIBLE = UiTone.OK_FILL.color.withAlpha(0xAA);
    public static final UiColor TOGGLE_HIDDEN = UiTone.PANEL.color.withAlpha(0xAA);
    public static final UiColor PANEL_BACKGROUND =
            UiTone.BACKGROUND.color.withAlpha(0xAA);
    public static final UiColor ROW_BACKGROUND = UiTone.RAISED.color.withAlpha(0x88);
    public static final UiColor SLOT_BACKGROUND = UiTone.WELL.color.withAlpha(0xAA);
    public static final UiColor ROW_HOVER_OVERLAY = UiTone.WHITE.color.withAlpha(0x33);
    public static final UiColor PRIMARY_TEXT = UiTone.TEXT.color;
    public static final UiColor TITLE_TEXT = UiTone.TEXT.color;
    public static final UiColor COUNT_TEXT = UiTone.WARN.color;
    public static final UiColor EMPTY_TEXT = UiTone.MUTED.color;

    private FunnelBufferStyle() {
    }

    public static UiColor toggle(boolean panelVisible) {
        return panelVisible ? TOGGLE_VISIBLE : TOGGLE_HIDDEN;
    }
}
