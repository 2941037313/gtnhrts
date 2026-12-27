package com.gtnhrts.ui.kit.theme;

/**
 * 快速建造窗口的共享语义色板。
 *
 * <p>本类只把模式、进度与状态语义映射为颜色，不决定文本、贴图、玩法动作或
 * Minecraft 绘制。生产和离屏 renderer 必须消费同一结果，避免“能点到的按钮”
 * 与截图中展示的按钮长期长成两套视觉。</p>
 */
public final class QuickBuildStyle {
    public static final UiColor MODE_IDLE_BACKGROUND = UiTone.RAISED.color;
    public static final UiColor MODE_HOVER_BACKGROUND = UiTone.HOVER.color;
    public static final UiColor MODE_ACTIVE_BACKGROUND = UiTone.SELECTED.color;
    public static final UiColor MODE_DISABLED_BACKGROUND = UiTone.DISABLED.color;
    public static final UiColor MODE_IDLE_BORDER = UiTone.BORDER.color;
    public static final UiColor MODE_HOVER_BORDER = UiTone.EDGE.color;
    public static final UiColor MODE_ACTIVE_BORDER = UiTone.ACCENT.color;
    public static final UiColor MODE_DISABLED_BORDER = UiTone.BORDER.color;
    public static final UiColor MODE_TEXT = UiTone.TEXT.color;
    public static final UiColor MODE_ACTIVE_TEXT = UiTone.ACCENT.color;
    public static final UiColor MODE_DISABLED_TEXT = UiTone.DISABLED_TEXT.color;
    public static final UiColor MODE_ANIMATION_OVERLAY =
            RtsMainlineTheme.SELECTION_ANIMATION_OVERLAY;
    public static final UiColor TRANSPARENT = RtsMainlineTheme.TRANSPARENT;

    public static final UiColor SECTION_TEXT = UiTone.SECONDARY.color;
    public static final UiColor VALUE_TEXT = UiTone.INFO.color;
    public static final UiColor CHAIN_SELECTED_BORDER = UiTone.ACCENT.color;
    public static final UiColor CHAIN_SELECTED_BACKGROUND = UiTone.SELECTED.color;
    public static final UiColor DIVIDER = UiTone.BORDER.color;
    public static final UiColor PROGRESS_TRACK = UiTone.WELL.color;
    public static final UiColor PROGRESS_FILL = UiTone.OK.color;
    public static final UiColor PROGRESS_IDLE_TICK = UiTone.BORDER.color;
    public static final UiColor SUCCESS_TEXT = UiTone.OK.color;
    public static final UiColor ERROR_TEXT = UiTone.DANGER.color;
    public static final UiColor HINT_TEXT = UiTone.MUTED.color;
    public static final UiColor DIMENSION_TEXT = UiTone.INFO.color;
    /** 正式模式圆点贴图不额外染色。 */
    public static final UiColor ICON_TINT = UiTone.WHITE.color;
    public static final UiColor TOOLTIP_BACKGROUND = RtsMainlineTheme.TOOLTIP_BACKGROUND;
    public static final UiColor TOOLTIP_BORDER = RtsMainlineTheme.TOOLTIP_BORDER;
    public static final UiColor TOOLTIP_TEXT = RtsMainlineTheme.BUTTON_TEXT;

    private QuickBuildStyle() {
    }

    public static ModeVisual mode(boolean enabled, boolean active, boolean hovered) {
        if (!enabled) {
            return new ModeVisual(
                    MODE_DISABLED_BACKGROUND,
                    MODE_DISABLED_BORDER,
                    MODE_DISABLED_TEXT);
        }
        if (active) {
            return new ModeVisual(
                    MODE_ACTIVE_BACKGROUND,
                    MODE_ACTIVE_BORDER,
                    MODE_ACTIVE_TEXT);
        }
        return new ModeVisual(
                hovered ? MODE_HOVER_BACKGROUND : MODE_IDLE_BACKGROUND,
                hovered ? MODE_HOVER_BORDER : MODE_IDLE_BORDER,
                MODE_TEXT);
    }

    /** 单个模式按钮已解析的视觉；不携带业务模式枚举，方便其它版本复用。 */
    public static final class ModeVisual {
        public final UiColor background;
        public final UiColor border;
        public final UiColor text;

        private ModeVisual(UiColor background, UiColor border, UiColor text) {
            this.background = background;
            this.border = border;
            this.text = text;
        }
    }
}
