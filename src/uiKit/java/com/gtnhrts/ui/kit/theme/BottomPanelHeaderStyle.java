package com.gtnhrts.ui.kit.theme;

/**
 * 底栏整体框体、页签、状态文字及右侧入口共享的语义色板。
 */
public final class BottomPanelHeaderStyle {
    public static final UiColor PANEL_BACKGROUND =
            UiTone.BACKGROUND.color.withAlpha(0xD0);
    public static final UiColor PANEL_BORDER_LIGHT = UiTone.EDGE.color;
    public static final UiColor PANEL_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor HEADER_BACKGROUND = UiTone.TITLE.color.withAlpha(0xCC);
    public static final UiColor LOGO_TEXT = UiTone.TEXT.color;
    public static final UiColor TAB_IDLE_BACKGROUND = UiTone.PANEL.color.withAlpha(0x88);
    public static final UiColor TAB_HOVER_BACKGROUND =
            UiTone.HOVER.color.withAlpha(0xAA);
    public static final UiColor TAB_ACTIVE_BACKGROUND =
            UiTone.SELECTED.color.withAlpha(0xCC);
    public static final UiColor TAB_IDLE_BORDER = UiTone.BORDER.color;
    public static final UiColor TAB_ACTIVE_BORDER = UiTone.ACCENT.color;
    public static final UiColor TAB_IDLE_TEXT = UiTone.SECONDARY.color;
    public static final UiColor TAB_ACTIVE_TEXT = UiTone.TEXT.color;
    public static final UiColor STATUS_TEXT = UiTone.SECONDARY.color;
    public static final UiColor ACTION_IDLE_BACKGROUND =
            UiTone.RAISED.color.withAlpha(0xAA);
    public static final UiColor ACTION_HOVER_BACKGROUND =
            UiTone.HOVER.color.withAlpha(0xCC);
    public static final UiColor ACTION_BORDER = UiTone.BORDER.color;
    public static final UiColor ACTION_TEXT = UiTone.TEXT.color;
    public static final UiColor REFRESH_SCANNING_BACKGROUND =
            UiTone.SELECTED.color.withAlpha(0xCC);
    public static final UiColor REFRESH_DIRTY_BACKGROUND =
            UiTone.OK_FILL.color.withAlpha(0xCC);
    public static final UiColor REFRESH_DIRTY_HOVER_BACKGROUND =
            UiTone.OK_HOVER.color.withAlpha(0xDD);
    public static final UiColor REFRESH_DIRTY_BORDER = UiTone.OK_EDGE.color;
    public static final UiColor PLUGIN_IDLE_BACKGROUND =
            UiTone.RAISED.color.withAlpha(0xAA);
    public static final UiColor PLUGIN_HOVER_BACKGROUND =
            UiTone.SELECTED_HOVER.color.withAlpha(0xCC);
    public static final UiColor PLUGIN_TEXT = UiTone.TEXT.color;
    public static final UiColor TAB_ANIMATION_OVERLAY =
            RtsMainlineTheme.SELECTION_ANIMATION_OVERLAY;
    public static final UiColor TRANSPARENT = RtsMainlineTheme.TRANSPARENT;

    private BottomPanelHeaderStyle() {
    }

    public static UiColor tabBackground(boolean active, boolean hovered) {
        if (active) {
            return TAB_ACTIVE_BACKGROUND;
        }
        return hovered ? TAB_HOVER_BACKGROUND : TAB_IDLE_BACKGROUND;
    }

    public static UiColor tabBorder(boolean active) {
        return active ? TAB_ACTIVE_BORDER : TAB_IDLE_BORDER;
    }

    public static UiColor tabText(boolean active) {
        return active ? TAB_ACTIVE_TEXT : TAB_IDLE_TEXT;
    }

    public static UiColor actionBackground(boolean hovered) {
        return hovered ? ACTION_HOVER_BACKGROUND : ACTION_IDLE_BACKGROUND;
    }

    public static UiColor refreshBackground(
            boolean scanning, boolean dirty, boolean hovered) {
        if (scanning) {
            return REFRESH_SCANNING_BACKGROUND;
        }
        if (dirty) {
            return hovered
                    ? REFRESH_DIRTY_HOVER_BACKGROUND
                    : REFRESH_DIRTY_BACKGROUND;
        }
        return actionBackground(hovered);
    }

    public static UiColor refreshBorder(boolean dirty) {
        return dirty ? REFRESH_DIRTY_BORDER : ACTION_BORDER;
    }

    public static UiColor pluginBackground(boolean hovered) {
        return hovered ? PLUGIN_HOVER_BACKGROUND : PLUGIN_IDLE_BACKGROUND;
    }
}
