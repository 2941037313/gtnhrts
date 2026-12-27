package com.gtnhrts.ui.kit.theme;

/**
 * 底栏搜索与分页工具条的共享语义色板。
 */
public final class BottomPanelBrowseStyle {
    public static final UiColor SEARCH_IDLE_BACKGROUND =
            UiTone.INPUT.color.withAlpha(0xAA);
    public static final UiColor SEARCH_FOCUSED_BACKGROUND =
            UiTone.FOCUSED_INPUT.color.withAlpha(0xCC);
    public static final UiColor SEARCH_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor SEARCH_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor CLEAR_IDLE_BACKGROUND =
            UiTone.RAISED.color.withAlpha(0xAA);
    public static final UiColor CLEAR_FOCUSED_BACKGROUND =
            UiTone.SELECTED.color.withAlpha(0xAA);
    public static final UiColor CLEAR_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor CLEAR_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor PAGE_BUTTON_BACKGROUND =
            UiTone.RAISED.color.withAlpha(0xAA);
    public static final UiColor TEXT = UiTone.TEXT.color;
    public static final UiColor MUTED_TEXT = UiTone.MUTED.color;
    public static final UiColor PLACEHOLDER_TEXT = UiTone.MUTED.color;

    private BottomPanelBrowseStyle() {
    }

    public static UiColor searchBackground(boolean focused) {
        return focused ? SEARCH_FOCUSED_BACKGROUND : SEARCH_IDLE_BACKGROUND;
    }

    public static UiColor clearBackground(boolean focused) {
        return focused ? CLEAR_FOCUSED_BACKGROUND : CLEAR_IDLE_BACKGROUND;
    }

    public static UiColor clearText(boolean hasValue) {
        return hasValue ? TEXT : MUTED_TEXT;
    }
}
