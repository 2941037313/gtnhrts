package com.gtnhrts.ui.kit.theme;

/**
 * 底栏合成区在生产和离屏预览之间共享的语义色板。
 *
 * <p>这里只描述“待应用搜索”“显示不可用配方”“可合成/缺料”等业务视觉，不拥有布局、文本或动作。</p>
 */
public final class BottomPanelCraftStyle {
    public static final UiColor PANEL_BACKGROUND = UiTone.PANEL.color.withAlpha(0xAA);
    public static final UiColor PANEL_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor PANEL_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor TITLE = UiTone.TEXT.color;

    public static final UiColor SEARCH_BACKGROUND = UiTone.INPUT.color.withAlpha(0xAA);
    public static final UiColor SEARCH_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor SEARCH_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor SEARCH_TEXT = UiTone.TEXT.color;
    public static final UiColor SEARCH_UNEDITABLE_TEXT = UiTone.MUTED.color;

    public static final UiColor BUTTON_IDLE = UiTone.RAISED.color.withAlpha(0xAA);
    public static final UiColor APPLY_DIRTY = UiTone.OK_FILL.color.withAlpha(0xAA);
    public static final UiColor TOGGLE_MAKE = UiTone.SELECTED.color.withAlpha(0xAA);
    public static final UiColor TOGGLE_ALL = UiTone.OK_FILL.color.withAlpha(0xAA);
    public static final UiColor BUTTON_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor TOGGLE_BORDER_LIGHT = UiTone.ACCENT_EDGE.color;
    public static final UiColor BUTTON_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor BUTTON_TEXT = UiTone.TEXT.color;
    public static final UiColor BUTTON_TEXT_IDLE = UiTone.SECONDARY.color;

    public static final UiColor SLOT_EMPTY = UiTone.WELL.color.withAlpha(0xAA);
    public static final UiColor SLOT_AVAILABLE = UiTone.OK_FILL.color.withAlpha(0xAA);
    public static final UiColor SLOT_UNAVAILABLE = UiTone.DANGER_FILL.color.withAlpha(0xAA);
    public static final UiColor SLOT_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor SLOT_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor SLOT_COUNT = UiTone.COUNT.color;
    public static final UiColor SLOT_UNAVAILABLE_OVERLAY =
            UiTone.SHADOW.color.withAlpha(0x44);
    public static final UiColor SLOT_HOVER_OVERLAY = UiTone.WHITE.color.withAlpha(0x22);

    private BottomPanelCraftStyle() {
    }

    public static UiColor applyBackground(boolean dirty) {
        return dirty ? APPLY_DIRTY : BUTTON_IDLE;
    }

    public static UiColor toggleBackground(boolean showUnavailable) {
        return showUnavailable ? TOGGLE_ALL : TOGGLE_MAKE;
    }

    public static UiColor slotBackground(boolean present, boolean available) {
        if (!present) {
            return SLOT_EMPTY;
        }
        return available ? SLOT_AVAILABLE : SLOT_UNAVAILABLE;
    }
}
