package com.gtnhrts.ui.kit.theme;

/**
 * 底部蓝图库的共享语义色板。
 *
 * <p>本类只解释搜索、卡片、损坏条目、材料完成度和动作状态，不拥有本地化文本、
 * 文件 IO、真实 ItemStack 或蓝图选择状态机。</p>
 */
public final class BlueprintLibraryStyle {
    public static final UiColor FRAME_BACKGROUND = UiTone.BACKGROUND.color;
    public static final UiColor FRAME_BORDER = UiTone.BORDER.color;
    public static final UiColor FRAME_DARK_BORDER = UiTone.SHADOW.color;

    public static final UiColor BUTTON_BACKGROUND = UiTone.RAISED.color;
    public static final UiColor BUTTON_HOVER_BACKGROUND = UiTone.HOVER.color;
    public static final UiColor BUTTON_ACTIVE_BACKGROUND = UiTone.SELECTED.color;
    public static final UiColor BUTTON_BORDER = UiTone.BORDER.color;
    public static final UiColor BUTTON_DARK_BORDER = UiTone.SHADOW.color;
    public static final UiColor BUTTON_TEXT = UiTone.TEXT.color;

    public static final UiColor SEARCH_BACKGROUND = UiTone.INPUT.color;
    public static final UiColor SEARCH_FOCUSED_BACKGROUND = UiTone.FOCUSED_INPUT.color;
    public static final UiColor SEARCH_BORDER = UiTone.BORDER.color;
    public static final UiColor SEARCH_DARK_BORDER = UiTone.SHADOW.color;
    public static final UiColor SEARCH_PLACEHOLDER_TEXT = UiTone.MUTED.color;
    public static final UiColor SEARCH_TEXT = BUTTON_TEXT;

    public static final UiColor ROW_IDLE_BACKGROUND = UiTone.PANEL.color;
    public static final UiColor ROW_READY_BACKGROUND = UiTone.OK_FILL.color;
    public static final UiColor ROW_HOVER_BACKGROUND = UiTone.HOVER.color;
    public static final UiColor ROW_SELECTED_BACKGROUND = UiTone.SELECTED.color;
    public static final UiColor ROW_INVALID_BACKGROUND = UiTone.DANGER_FILL.color;
    public static final UiColor ROW_INVALID_SELECTED_BACKGROUND = UiTone.DANGER_HOVER.color;
    public static final UiColor ROW_NAME_TEXT = BUTTON_TEXT;
    public static final UiColor ROW_INVALID_TEXT = UiTone.DANGER.color;
    public static final UiColor ROW_SIZE_TEXT = UiTone.SECONDARY.color;
    public static final UiColor ROW_PERCENT_READY_TEXT = UiTone.OK.color;
    public static final UiColor ROW_PERCENT_TEXT = UiTone.WARN.color;

    public static final UiColor PROGRESS_TRACK = UiTone.WELL.color;
    public static final UiColor PROGRESS_READY = UiTone.OK.color;
    public static final UiColor PROGRESS_PARTIAL = UiTone.WARN.color;

    public static final UiColor PRIMARY_TEXT = BUTTON_TEXT;
    public static final UiColor SECONDARY_TEXT = UiTone.SECONDARY.color;
    public static final UiColor INVALID_TEXT = UiTone.DANGER.color;
    public static final UiColor READY_TEXT = UiTone.OK.color;
    public static final UiColor WARNING_TEXT = UiTone.WARN.color;
    public static final UiColor STATUS_DEFAULT_TEXT = UiTone.MUTED.color;
    public static final UiColor STATUS_SUCCESS_TEXT = UiTone.OK.color;
    public static final UiColor STATUS_ERROR_TEXT = UiTone.DANGER.color;
    public static final UiColor CAPTURE_WARNING_TEXT = WARNING_TEXT;
    public static final UiColor PREVIEW_SLOT_BACKGROUND = UiTone.WELL.color;

    private BlueprintLibraryStyle() {
    }

    public static FrameVisual button(
            boolean hovered,
            boolean active) {
        return new FrameVisual(
                active
                        ? BUTTON_ACTIVE_BACKGROUND
                        : hovered
                                ? BUTTON_HOVER_BACKGROUND
                                : BUTTON_BACKGROUND,
                BUTTON_BORDER,
                BUTTON_DARK_BORDER,
                BUTTON_TEXT);
    }

    public static FrameVisual search(boolean focused) {
        return new FrameVisual(
                focused
                        ? SEARCH_FOCUSED_BACKGROUND
                        : SEARCH_BACKGROUND,
                SEARCH_BORDER,
                SEARCH_DARK_BORDER,
                focused ? SEARCH_TEXT : SEARCH_PLACEHOLDER_TEXT);
    }

    public static UiColor rowBackground(
            boolean valid,
            boolean ready,
            boolean selected,
            boolean hovered) {
        if (!valid) {
            return selected
                    ? ROW_INVALID_SELECTED_BACKGROUND
                    : ROW_INVALID_BACKGROUND;
        }
        if (selected) {
            return ROW_SELECTED_BACKGROUND;
        }
        if (hovered) {
            return ROW_HOVER_BACKGROUND;
        }
        return ready ? ROW_READY_BACKGROUND : ROW_IDLE_BACKGROUND;
    }

    public static UiColor progress(boolean ready) {
        return ready ? PROGRESS_READY : PROGRESS_PARTIAL;
    }

    public static final class FrameVisual {
        public final UiColor background, border, darkBorder, text;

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
