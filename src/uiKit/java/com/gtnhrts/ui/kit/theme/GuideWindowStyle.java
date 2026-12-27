package com.gtnhrts.ui.kit.theme;

/** 指南主题行、正文、提示与滚动条的共享语义色板。 */
public final class GuideWindowStyle {
    public static final UiColor TOPIC_SELECTED_BACKGROUND =
            UiTone.SELECTED.color.withAlpha(0xCC);
    public static final UiColor TOPIC_IDLE_BACKGROUND =
            UiTone.RAISED.color.withAlpha(0x88);
    public static final UiColor TOPIC_SELECTED_BORDER_LIGHT = UiTone.ACCENT.color;
    public static final UiColor TOPIC_IDLE_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor TOPIC_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor TOPIC_SELECTED_CONTENT = UiTone.TEXT.color;
    public static final UiColor TOPIC_IDLE_CONTENT = UiTone.SECONDARY.color;
    public static final UiColor TITLE_TEXT = RtsMainlineTheme.GUIDE_HINT;
    public static final UiColor BODY_TEXT = UiTone.SECONDARY.color;
    public static final UiColor HINT_TEXT = RtsMainlineTheme.GUIDE_HINT;
    public static final UiColor SCROLLBAR_TRACK = UiTone.SHADOW.color.withAlpha(0x55);
    public static final UiColor SCROLLBAR_KNOB =
            UiTone.ACCENT_EDGE.color.withAlpha(0xCC);

    private GuideWindowStyle() {
    }

    public static UiColor topicBackground(boolean selected) {
        return selected ? TOPIC_SELECTED_BACKGROUND : TOPIC_IDLE_BACKGROUND;
    }

    public static UiColor topicBorderLight(boolean selected) {
        return selected ? TOPIC_SELECTED_BORDER_LIGHT : TOPIC_IDLE_BORDER_LIGHT;
    }

    public static UiColor topicContent(boolean selected) {
        return selected ? TOPIC_SELECTED_CONTENT : TOPIC_IDLE_CONTENT;
    }
}
