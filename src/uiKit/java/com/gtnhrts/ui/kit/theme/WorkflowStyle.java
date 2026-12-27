package com.gtnhrts.ui.kit.theme;

/**
 * 工作流行、进度条和三枚动作键的共享语义色板。
 *
 * <p>本类只解析活动/挂起、保护、暂停与悬停状态，不拥有文本、工作流命令或网络副作用。
 * 生产和离屏 renderer 共用这些结果，避免同一条工作流在两侧形成不同的警告层级。</p>
 */
public final class WorkflowStyle {
    public static final UiColor ACTIVE_BACKGROUND = UiTone.PANEL.color;
    public static final UiColor ACTIVE_HOVER_BACKGROUND = UiTone.HOVER.color;
    public static final UiColor ACTIVE_BORDER = UiTone.BORDER.color;
    public static final UiColor ACTIVE_TEXT = UiTone.TEXT.color;
    public static final UiColor ACTIVE_PROGRESS_TRACK = UiTone.INPUT.color;
    public static final UiColor ACTIVE_PROGRESS_FILL = UiTone.OK_HOVER.color;
    public static final UiColor ACTIVE_PROGRESS_BORDER = UiTone.OK_EDGE.color;
    public static final UiColor ACTIVE_DARK_BORDER = UiTone.SHADOW.color;
    public static final UiColor ACTIVE_PROGRESS_DARK_BORDER = UiTone.SHADOW.color;
    public static final UiColor ACTIVE_PROGRESS_TEXT = UiTone.TEXT.color;

    public static final UiColor SUSPENDED_BACKGROUND = UiTone.WARN_FILL.color;
    public static final UiColor SUSPENDED_HOVER_BACKGROUND = UiTone.WARN_HOVER.color;
    public static final UiColor SUSPENDED_BORDER = UiTone.WARN.color;
    public static final UiColor SUSPENDED_TEXT = UiTone.WARN.color;
    public static final UiColor SUSPENDED_PROGRESS_TRACK = UiTone.INPUT.color;
    public static final UiColor SUSPENDED_PROGRESS_FILL = UiTone.WARN_HOVER.color;
    public static final UiColor SUSPENDED_PROGRESS_BORDER = UiTone.WARN.color;
    public static final UiColor SUSPENDED_DARK_BORDER = UiTone.SHADOW.color;
    public static final UiColor SUSPENDED_PROGRESS_DARK_BORDER = UiTone.SHADOW.color;
    public static final UiColor SUSPENDED_PROGRESS_TEXT = UiTone.TEXT.color;

    public static final UiColor PROTECTED_BACKGROUND = UiTone.SELECTED.color;
    public static final UiColor PROTECTED_HOVER_BACKGROUND = UiTone.SELECTED_HOVER.color;
    public static final UiColor PROTECTED_BORDER = UiTone.ACCENT_EDGE.color;
    public static final UiColor PROTECTED_TEXT = UiTone.ACCENT.color;
    public static final UiColor PROTECTED_PROGRESS_FILL = UiTone.ACCENT_FILL.color;
    public static final UiColor PROTECTED_PROGRESS_BORDER = UiTone.ACCENT_EDGE.color;

    public static final UiColor PROTECT_IDLE_BACKGROUND = UiTone.RAISED.color;
    public static final UiColor PROTECT_IDLE_HOVER_BACKGROUND = UiTone.HOVER.color;
    public static final UiColor PROTECT_ACTIVE_BACKGROUND = UiTone.SELECTED.color;
    public static final UiColor PROTECT_ACTIVE_HOVER_BACKGROUND = UiTone.SELECTED_HOVER.color;
    public static final UiColor PROTECT_IDLE_TEXT = UiTone.SECONDARY.color;
    public static final UiColor BUTTON_TEXT = UiTone.TEXT.color;

    public static final UiColor RESUME_BACKGROUND = UiTone.OK_FILL.color;
    public static final UiColor RESUME_HOVER_BACKGROUND = UiTone.OK_HOVER.color;
    public static final UiColor RESUME_BORDER = UiTone.OK_EDGE.color;
    public static final UiColor RESUME_DARK_BORDER = UiTone.SHADOW.color;
    public static final UiColor SUSPENDED_RESUME_DARK_BORDER = UiTone.SHADOW.color;
    public static final UiColor PAUSE_BACKGROUND = UiTone.WARN_FILL.color;
    public static final UiColor PAUSE_HOVER_BACKGROUND = UiTone.WARN_HOVER.color;
    public static final UiColor PAUSE_BORDER = UiTone.WARN.color;
    public static final UiColor DELETE_BACKGROUND = UiTone.DANGER_FILL.color;
    public static final UiColor DELETE_HOVER_BACKGROUND = UiTone.DANGER_HOVER.color;
    public static final UiColor DELETE_BORDER = UiTone.DANGER.color;
    public static final UiColor DELETE_DARK_BORDER = UiTone.SHADOW.color;

    private WorkflowStyle() {
    }

    public static RowVisual row(
            boolean suspended,
            boolean protectedWorkflow,
            boolean hovered) {
        UiColor dark = suspended
                ? SUSPENDED_DARK_BORDER
                : ACTIVE_DARK_BORDER;
        UiColor progressTrack = suspended
                ? SUSPENDED_PROGRESS_TRACK
                : ACTIVE_PROGRESS_TRACK;
        UiColor progressDark = suspended
                ? SUSPENDED_PROGRESS_DARK_BORDER
                : ACTIVE_PROGRESS_DARK_BORDER;
        UiColor progressText = suspended
                ? SUSPENDED_PROGRESS_TEXT
                : ACTIVE_PROGRESS_TEXT;
        if (protectedWorkflow) {
            return new RowVisual(
                    hovered
                            ? PROTECTED_HOVER_BACKGROUND
                            : PROTECTED_BACKGROUND,
                    PROTECTED_BORDER,
                    dark,
                    PROTECTED_TEXT,
                    progressTrack,
                    PROTECTED_PROGRESS_FILL,
                    PROTECTED_PROGRESS_BORDER,
                    progressDark,
                    progressText);
        }
        return new RowVisual(
                suspended
                        ? (hovered
                                ? SUSPENDED_HOVER_BACKGROUND
                                : SUSPENDED_BACKGROUND)
                        : (hovered
                                ? ACTIVE_HOVER_BACKGROUND
                                : ACTIVE_BACKGROUND),
                suspended ? SUSPENDED_BORDER : ACTIVE_BORDER,
                dark,
                suspended ? SUSPENDED_TEXT : ACTIVE_TEXT,
                progressTrack,
                suspended
                        ? SUSPENDED_PROGRESS_FILL
                        : ACTIVE_PROGRESS_FILL,
                suspended
                        ? SUSPENDED_PROGRESS_BORDER
                        : ACTIVE_PROGRESS_BORDER,
                progressDark,
                progressText);
    }

    public static ButtonVisual protect(
            boolean protectedWorkflow,
            boolean hovered) {
        return new ButtonVisual(
                protectedWorkflow
                        ? (hovered
                                ? PROTECT_ACTIVE_HOVER_BACKGROUND
                                : PROTECT_ACTIVE_BACKGROUND)
                        : (hovered
                                ? PROTECT_IDLE_HOVER_BACKGROUND
                                : PROTECT_IDLE_BACKGROUND),
                protectedWorkflow ? PROTECTED_BORDER : ACTIVE_BORDER,
                ACTIVE_DARK_BORDER,
                protectedWorkflow ? BUTTON_TEXT : PROTECT_IDLE_TEXT);
    }

    public static ButtonVisual action(
            boolean suspended,
            boolean paused,
            boolean hovered) {
        boolean resume = suspended || paused;
        return new ButtonVisual(
                resume
                        ? (hovered
                                ? RESUME_HOVER_BACKGROUND
                                : RESUME_BACKGROUND)
                        : (hovered
                                ? PAUSE_HOVER_BACKGROUND
                                : PAUSE_BACKGROUND),
                resume ? RESUME_BORDER : PAUSE_BORDER,
                suspended
                        ? SUSPENDED_RESUME_DARK_BORDER
                        : RESUME_DARK_BORDER,
                BUTTON_TEXT);
    }

    public static ButtonVisual delete(boolean hovered) {
        return new ButtonVisual(
                hovered
                        ? DELETE_HOVER_BACKGROUND
                        : DELETE_BACKGROUND,
                DELETE_BORDER,
                DELETE_DARK_BORDER,
                BUTTON_TEXT);
    }

    public static final class RowVisual {
        public final UiColor background;
        public final UiColor border;
        public final UiColor darkBorder;
        public final UiColor labelText;
        public final UiColor progressTrack;
        public final UiColor progressFill;
        public final UiColor progressBorder;
        public final UiColor progressDarkBorder;
        public final UiColor progressText;

        private RowVisual(
                UiColor background,
                UiColor border,
                UiColor darkBorder,
                UiColor labelText,
                UiColor progressTrack,
                UiColor progressFill,
                UiColor progressBorder,
                UiColor progressDarkBorder,
                UiColor progressText) {
            this.background = background;
            this.border = border;
            this.darkBorder = darkBorder;
            this.labelText = labelText;
            this.progressTrack = progressTrack;
            this.progressFill = progressFill;
            this.progressBorder = progressBorder;
            this.progressDarkBorder = progressDarkBorder;
            this.progressText = progressText;
        }
    }

    public static final class ButtonVisual {
        public final UiColor background;
        public final UiColor border;
        public final UiColor darkBorder;
        public final UiColor text;

        private ButtonVisual(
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
