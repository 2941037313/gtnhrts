package com.gtnhrts.ui.kit.theme;

import com.gtnhrts.ui.core.storage.StorageUiStatus;

/**
 * 绑定储存详情的共享语义色板。
 *
 * <p>这里只解释加载状态、行 hover、优先级、仅提取和解绑状态，不拥有文本、ItemStack、
 * EditBox 或网络副作用。</p>
 */
public final class StorageWindowStyle {
    public static final UiColor HEADER_TEXT = UiTone.TEXT.color;
    public static final UiColor COLUMN_TEXT = UiTone.MUTED.color;
    public static final UiColor ROW_LABEL_TEXT = UiTone.SECONDARY.color;
    public static final UiColor ROW_POSITION_TEXT = COLUMN_TEXT;
    public static final UiColor STATUS_WARNING_TEXT = UiTone.WARN.color;
    public static final UiColor STATUS_FAILED_TEXT = UiTone.DANGER.color;
    public static final UiColor STATUS_DETAIL_TEXT = UiTone.SECONDARY.color;

    public static final UiColor ROW_BACKGROUND = UiTone.PANEL.color.withAlpha(0xAA);
    public static final UiColor ROW_HOVER_BACKGROUND = UiTone.HOVER.color.withAlpha(0xCC);
    public static final UiColor ROW_BORDER = UiTone.BORDER.color;
    public static final UiColor ROW_DARK_BORDER = UiTone.SHADOW.color;

    public static final UiColor PLACEHOLDER_BACKGROUND = UiTone.WELL.color.withAlpha(0xAA);
    public static final UiColor PLACEHOLDER_BORDER = ROW_BORDER;

    public static final UiColor PRIORITY_BACKGROUND = UiTone.RAISED.color.withAlpha(0xAA);
    public static final UiColor PRIORITY_HOVER_BACKGROUND =
            UiTone.SELECTED_HOVER.color.withAlpha(0xCC);
    public static final UiColor PRIORITY_HOVER_BORDER = UiTone.ACCENT.color;
    public static final UiColor PRIORITY_TEXT = ROW_LABEL_TEXT;

    public static final UiColor EXTRACT_IDLE_BACKGROUND = ROW_BACKGROUND;
    public static final UiColor EXTRACT_IDLE_HOVER_BACKGROUND =
            PRIORITY_HOVER_BACKGROUND;
    public static final UiColor EXTRACT_ACTIVE_BACKGROUND = UiTone.EXTRACT_FILL.color;
    public static final UiColor EXTRACT_ACTIVE_HOVER_BACKGROUND =
            UiTone.DANGER_HOVER.color;
    public static final UiColor EXTRACT_ACTIVE_BORDER = UiTone.EXTRACT.color;
    public static final UiColor EXTRACT_ACTIVE_HOVER_BORDER =
            UiTone.EXTRACT.color;
    public static final UiColor EXTRACT_IDLE_TEXT = UiTone.SECONDARY.color;
    public static final UiColor EXTRACT_ACTIVE_TEXT = UiTone.EXTRACT.color;

    public static final UiColor UNLINK_BACKGROUND = UiTone.DANGER_FILL.color.withAlpha(0xAA);
    public static final UiColor UNLINK_HOVER_BACKGROUND =
            UiTone.DANGER_HOVER.color.withAlpha(0xCC);
    public static final UiColor UNLINK_BORDER = UiTone.DANGER.color;
    public static final UiColor UNLINK_HOVER_BORDER = UiTone.DANGER.color;
    public static final UiColor UNLINK_DARK_BORDER = UiTone.SHADOW.color;
    public static final UiColor UNLINK_TEXT = UiTone.DANGER.color;

    public static final UiColor SCROLLBAR_TRACK = PRIORITY_BACKGROUND;
    public static final UiColor SCROLLBAR_INSET = UiTone.WELL.color.withAlpha(0x88);
    public static final UiColor SCROLLBAR_THUMB = PRIORITY_HOVER_BORDER;

    private StorageWindowStyle() {
    }

    public static UiColor statusText(StorageUiStatus status) {
        return status == StorageUiStatus.FAILED
                ? STATUS_FAILED_TEXT
                : STATUS_WARNING_TEXT;
    }

    public static FrameVisual row(boolean hovered) {
        return new FrameVisual(
                hovered ? ROW_HOVER_BACKGROUND : ROW_BACKGROUND,
                ROW_BORDER,
                ROW_DARK_BORDER,
                ROW_LABEL_TEXT);
    }

    public static FrameVisual priority(boolean hovered) {
        return new FrameVisual(
                hovered
                        ? PRIORITY_HOVER_BACKGROUND
                        : PRIORITY_BACKGROUND,
                hovered ? PRIORITY_HOVER_BORDER : ROW_BORDER,
                ROW_DARK_BORDER,
                PRIORITY_TEXT);
    }

    public static FrameVisual extract(
            boolean extractOnly,
            boolean hovered) {
        if (extractOnly) {
            return new FrameVisual(
                    hovered
                            ? EXTRACT_ACTIVE_HOVER_BACKGROUND
                            : EXTRACT_ACTIVE_BACKGROUND,
                    hovered
                            ? EXTRACT_ACTIVE_HOVER_BORDER
                            : EXTRACT_ACTIVE_BORDER,
                    ROW_DARK_BORDER,
                    EXTRACT_ACTIVE_TEXT);
        }
        return new FrameVisual(
                hovered
                        ? EXTRACT_IDLE_HOVER_BACKGROUND
                        : EXTRACT_IDLE_BACKGROUND,
                hovered ? PRIORITY_HOVER_BORDER : ROW_BORDER,
                ROW_DARK_BORDER,
                EXTRACT_IDLE_TEXT);
    }

    public static FrameVisual unlink(boolean hovered) {
        return new FrameVisual(
                hovered ? UNLINK_HOVER_BACKGROUND : UNLINK_BACKGROUND,
                hovered ? UNLINK_HOVER_BORDER : UNLINK_BORDER,
                UNLINK_DARK_BORDER,
                UNLINK_TEXT);
    }

    public static final class FrameVisual {
        public final UiColor background;
        public final UiColor border;
        public final UiColor darkBorder;
        public final UiColor text;

        private FrameVisual(
                UiColor background,
                UiColor border,
                UiColor darkBorder,
                UiColor text) {
            this.background = background;
            this.border = border;
            this.darkBorder = darkBorder;
            this.text = text;
        }
    }
}
