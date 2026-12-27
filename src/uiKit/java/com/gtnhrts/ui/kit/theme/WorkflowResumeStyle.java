package com.gtnhrts.ui.kit.theme;

/**
 * 普通放置恢复窗与蓝图材料恢复窗的共享语义色。
 *
 * <p>颜色只表达统计、材料充足性和恢复策略，不拥有扫描结果或网络命令。</p>
 */
public final class WorkflowResumeStyle {
    public static final UiColor DIVIDER = UiTone.BORDER.color;
    public static final UiColor LABEL_TEXT = UiTone.SECONDARY.color;
    public static final UiColor PRIMARY_TEXT = UiTone.TEXT.color;
    public static final UiColor SECONDARY_TEXT = UiTone.ACCENT.color;
    public static final UiColor PROGRESS_TEXT = UiTone.WARN.color;
    public static final UiColor SUCCESS_TEXT = UiTone.OK.color;
    public static final UiColor WARNING_TEXT = UiTone.WARN.color;
    public static final UiColor ERROR_TEXT = UiTone.DANGER.color;
    public static final UiColor ITEM_TEXT = UiTone.TEXT.color;
    public static final UiColor DISABLED_TEXT = UiTone.DISABLED_TEXT.color;

    public static final UiColor PLACEHOLDER_BACKGROUND = UiTone.WELL.color.withAlpha(0xAA);
    public static final UiColor PLACEHOLDER_BORDER = UiTone.BORDER.color;

    private WorkflowResumeStyle() {
    }

    public static ActionVisual action(
            ActionKind kind,
            boolean enabled,
            boolean hovered) {
        if (!enabled) {
            return new ActionVisual(
                    UiTone.DISABLED.color.withAlpha(0xCC),
                    UiTone.BORDER.color,
                    kind == ActionKind.OVERWRITE
                            ? UiTone.SHADOW.color
                            : UiTone.SHADOW.color,
                    DISABLED_TEXT);
        }
        if (kind == ActionKind.OVERWRITE) {
            return new ActionVisual(
                    hovered
                            ? UiTone.WARN_HOVER.color.withAlpha(0xCC)
                            : UiTone.WARN_FILL.color.withAlpha(0xCC),
                    PROGRESS_TEXT,
                    UiTone.SHADOW.color,
                    ITEM_TEXT);
        }
        if (kind == ActionKind.SKIP) {
            return new ActionVisual(
                    hovered
                            ? UiTone.SELECTED_HOVER.color.withAlpha(0xCC)
                            : UiTone.SELECTED.color.withAlpha(0xCC),
                    UiTone.ACCENT.color,
                    UiTone.SHADOW.color,
                    ITEM_TEXT);
        }
        return new ActionVisual(
                hovered
                        ? UiTone.OK_HOVER.color.withAlpha(0xCC)
                        : UiTone.OK_FILL.color.withAlpha(0xCC),
                UiTone.OK_EDGE.color,
                UiTone.SHADOW.color,
                ITEM_TEXT);
    }

    public enum ActionKind {
        RESUME,
        SKIP,
        OVERWRITE
    }

    public static final class ActionVisual {
        public final UiColor background;
        public final UiColor border;
        public final UiColor darkBorder;
        public final UiColor text;

        private ActionVisual(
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
