package com.gtnhrts.ui.kit.theme;

/**
 * 底栏分类树的共享语义色板。
 *
 * <p>生产 renderer 与离屏预览共同读取这些颜色；本类不决定分类几何、文字内容或
 * 点击动作，避免分类栏再次出现一套生产色值和一套截图色值。</p>
 */
public final class BottomPanelCategoryStyle {
    public static final UiColor PANEL_BACKGROUND = UiTone.PANEL.color.withAlpha(0x88);
    public static final UiColor SCROLL_BUTTON_BACKGROUND =
            UiTone.RAISED.color.withAlpha(0xAA);
    public static final UiColor ROW_IDLE_BACKGROUND =
            UiTone.BACKGROUND.color.withAlpha(0x66);
    public static final UiColor ROW_SELECTED_BACKGROUND = UiTone.SELECTED.color;
    public static final UiColor TOGGLE_BACKGROUND = UiTone.RAISED.color.withAlpha(0xAA);
    public static final UiColor TITLE_TEXT = UiTone.TEXT.color;
    public static final UiColor ROW_TEXT = UiTone.SECONDARY.color;
    public static final UiColor ROW_SELECTED_TEXT = UiTone.ACCENT.color;

    private BottomPanelCategoryStyle() {
    }

    public static UiColor rowBackground(boolean selected) {
        return selected ? ROW_SELECTED_BACKGROUND : ROW_IDLE_BACKGROUND;
    }

    public static UiColor rowText(boolean selected) {
        return selected ? ROW_SELECTED_TEXT : ROW_TEXT;
    }
}
