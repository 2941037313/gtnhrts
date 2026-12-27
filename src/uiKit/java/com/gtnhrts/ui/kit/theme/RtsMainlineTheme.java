package com.gtnhrts.ui.kit.theme;

/**
 * 当前材质固定栏与浮窗的语义颜色。
 *
 * <p>值来自生产绘制代码；预览器不得自行发明另一套调色盘。平台代码可以只在
 * 边界处把 {@link UiColor#toArgb()} 转成自己的颜色表示。</p>
 */
public final class RtsMainlineTheme {
    public static final UiColor TRANSPARENT = new UiColor(0x00000000);

    public static final UiColor TOP_BAR_BACKGROUND = UiTone.TITLE.color.withAlpha(0xE8);
    public static final UiColor WINDOW_BACKGROUND = UiTone.PANEL.color.withAlpha(0xF2);
    public static final UiColor WINDOW_BORDER_LIGHT = UiTone.EDGE.color;
    public static final UiColor WINDOW_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor WINDOW_BORDER_HOVER_LIGHT = UiTone.ACCENT.color;
    public static final UiColor WINDOW_BORDER_HOVER_DARK = UiTone.SHADOW.color;
    public static final UiColor WINDOW_TITLE = UiTone.TITLE.color;
    public static final UiColor WINDOW_TITLE_TEXT = UiTone.TEXT.color;

    public static final UiColor BOTTOM_BACKGROUND =
            UiTone.BACKGROUND.color.withAlpha(0xEC);
    public static final UiColor BOTTOM_HEADER = UiTone.TITLE.color;
    public static final UiColor BOTTOM_BORDER_LIGHT = UiTone.EDGE.color;
    public static final UiColor BOTTOM_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor TAB_ACTIVE = UiTone.SELECTED.color;
    public static final UiColor TAB_ACTIVE_BORDER = UiTone.ACCENT.color;
    public static final UiColor TAB_IDLE = UiTone.PANEL.color;
    public static final UiColor TAB_IDLE_BORDER = UiTone.BORDER.color;
    public static final UiColor PRIMARY_TEXT = UiTone.TEXT.color;
    public static final UiColor SECONDARY_TEXT = UiTone.SECONDARY.color;
    public static final UiColor MUTED_TEXT = UiTone.MUTED.color;

    public static final UiColor CONTROL_IDLE_BACKGROUND = UiTone.RAISED.color;
    public static final UiColor CONTROL_IDLE_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor CONTROL_IDLE_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor CONTROL_IDLE_ICON = UiTone.SECONDARY.color;
    public static final UiColor CONTROL_HOVER_BACKGROUND = UiTone.HOVER.color;
    public static final UiColor CONTROL_HOVER_BORDER_LIGHT = UiTone.ACCENT_EDGE.color;
    public static final UiColor CONTROL_HOVER_ICON = UiTone.TEXT.color;
    public static final UiColor CONTROL_PRESSED_BACKGROUND = UiTone.PRESSED.color;
    public static final UiColor CONTROL_PRESSED_BORDER_LIGHT = UiTone.ACCENT_EDGE.color;
    public static final UiColor CONTROL_SELECTED_BACKGROUND = UiTone.SELECTED.color;
    public static final UiColor CONTROL_SELECTED_BORDER_LIGHT = UiTone.ACCENT.color;
    public static final UiColor CONTROL_SELECTED_ICON = UiTone.ACCENT.color;
    public static final UiColor CONTROL_DISABLED_OVERLAY =
            UiTone.SHADOW.color.withAlpha(0x88);
    public static final UiColor CONTROL_PENDING = UiTone.WARN.color;
    public static final UiColor CONTROL_ERROR = UiTone.DANGER.color;

    public static final UiColor BUTTON_BACKGROUND = UiTone.RAISED.color;
    public static final UiColor BUTTON_PRIMARY_BACKGROUND = UiTone.SELECTED.color;
    public static final UiColor BUTTON_DESTRUCTIVE_BACKGROUND = UiTone.DANGER_FILL.color;
    public static final UiColor BUTTON_BORDER_LIGHT = UiTone.EDGE.color;
    public static final UiColor BUTTON_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor BUTTON_TEXT = UiTone.TEXT.color;

    public static final UiColor INPUT_BACKGROUND = UiTone.INPUT.color;
    public static final UiColor INPUT_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor INPUT_BORDER_DARK = UiTone.SHADOW.color;

    public static final UiColor STATUS_LINKED = UiTone.OK.color;
    public static final UiColor STATUS_UNLINKED = UiTone.WARN.color;
    public static final UiColor GUIDE_HINT = UiTone.ACCENT.color;
    public static final UiColor TOOLTIP_BACKGROUND = UiTone.INPUT.color.withAlpha(0xF5);
    public static final UiColor TOOLTIP_BORDER = UiTone.ACCENT_EDGE.color;
    public static final UiColor SLOT_COUNT_BACKGROUND =
            UiTone.COUNT_PLATE.color.withAlpha(0xD8);

    public static final UiColor SELECTION_ANIMATION_OVERLAY =
            UiTone.ACCENT.color.withAlpha(0x40);

    private RtsMainlineTheme() {
    }
}
