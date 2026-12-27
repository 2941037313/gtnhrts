package com.gtnhrts.ui.kit.theme;

/**
 * 模式轮盘与放置状态轮盘共用的语义色板。
 *
 * <p>本类只拥有轮盘轨道、选项状态、标签与提示的视觉映射，不拥有轮盘几何、
 * 命中检测或 Minecraft 方块模型渲染。透明度缩放和悬停插值也集中在这里，
 * 避免两个生产轮盘各自复制一套 ARGB 位运算。</p>
 */
public final class ModeWheelStyle {
    public static final UiColor TRACK_BACKGROUND =
            UiTone.BACKGROUND.color.withAlpha(0x36);
    public static final UiColor TRACK_BORDER = UiTone.EDGE.color.withAlpha(0xB8);
    public static final UiColor PLACEMENT_TRACK = UiTone.BORDER.color.withAlpha(0x90);
    public static final UiColor CENTER_DOT = UiTone.ACCENT.color;
    public static final UiColor CENTER_BRACKET = UiTone.MUTED.color.withAlpha(0xCC);

    public static final UiColor OPTION_BORDER_IDLE = UiTone.BORDER.color;
    public static final UiColor OPTION_BORDER_HOVER = UiTone.ACCENT.color;
    public static final UiColor OPTION_BORDER_CURRENT = UiTone.OK.color;
    public static final UiColor OPTION_BACKGROUND_IDLE =
            UiTone.BACKGROUND.color.withAlpha(0xE0);
    public static final UiColor OPTION_BACKGROUND_HOVER =
            UiTone.SELECTED.color.withAlpha(0xEE);
    public static final UiColor OPTION_BACKGROUND_CURRENT =
            UiTone.OK_FILL.color.withAlpha(0xE8);

    public static final UiColor LABEL_BACKGROUND = UiTone.TITLE.color.withAlpha(0xE8);
    public static final UiColor LABEL_TEXT = UiTone.TEXT.color;
    public static final UiColor HINT_TEXT = UiTone.MUTED.color;

    public static UiColor optionBorder(boolean current, double hoverProgress) {
        if (hoverProgress > 0.01D) {
            return UiColor.interpolate(
                    OPTION_BORDER_IDLE, OPTION_BORDER_HOVER, hoverProgress);
        }
        return current ? OPTION_BORDER_CURRENT : OPTION_BORDER_IDLE;
    }

    public static UiColor optionBackground(boolean current, double hoverProgress) {
        if (hoverProgress > 0.01D) {
            return UiColor.interpolate(
                    OPTION_BACKGROUND_IDLE, OPTION_BACKGROUND_HOVER, hoverProgress);
        }
        return current ? OPTION_BACKGROUND_CURRENT : OPTION_BACKGROUND_IDLE;
    }

    public static UiColor pageBorder(boolean hovered) {
        return hovered ? OPTION_BORDER_HOVER : OPTION_BORDER_IDLE;
    }

    public static UiColor pageBackground(boolean hovered) {
        return hovered ? OPTION_BACKGROUND_HOVER : OPTION_BACKGROUND_IDLE;
    }

    /** 按原颜色的透明通道缩放，并把异常进度钳制到可绘制范围。 */
    public static UiColor multiplyAlpha(UiColor color, double multiplier) {
        if (color == null) {
            throw new IllegalArgumentException("color must not be null");
        }
        if (Double.isNaN(multiplier) || Double.isInfinite(multiplier)) {
            throw new IllegalArgumentException("multiplier must be finite");
        }
        double clamped = Math.max(0.0D, Math.min(1.0D, multiplier));
        return color.withAlpha((int) Math.round(color.alpha() * clamped));
    }

    private ModeWheelStyle() {
    }
}
