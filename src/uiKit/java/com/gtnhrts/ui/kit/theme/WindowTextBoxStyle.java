package com.gtnhrts.ui.kit.theme;

/** RTS 浮窗文本框的共享语义色板。 */
public final class WindowTextBoxStyle {
    public static final UiColor TEXT = UiTone.TEXT.color;
    public static final UiColor TEXT_UNEDITABLE = UiTone.DISABLED_TEXT.color;
    public static final UiColor BACKGROUND = UiTone.INPUT.color;
    public static final UiColor BORDER = UiTone.BORDER.color;
    public static final UiColor BORDER_FOCUSED = UiTone.ACCENT.color;
    public static final UiColor PLACEHOLDER = UiTone.MUTED.color;

    private WindowTextBoxStyle() {
    }

    public static UiColor border(boolean focused) {
        return focused ? BORDER_FOCUSED : BORDER;
    }
}
