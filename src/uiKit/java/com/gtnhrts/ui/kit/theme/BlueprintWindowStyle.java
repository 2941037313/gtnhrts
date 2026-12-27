package com.gtnhrts.ui.kit.theme;

/**
 * 蓝图放置/捕获浮窗内容区的共享语义色板。
 *
 * <p>本类只表达区块、状态、轴标签、文本框遮罩和主动作的视觉语义；不拥有蓝图状态、
 * Minecraft 字体、物品绘制或按钮副作用。生产窗口与离屏回放必须消费同一组 token，
 * 这样捕获阶段和放置阶段不会再分别维护颜色常量。</p>
 */
public final class BlueprintWindowStyle {
    public static final UiColor SECTION_BACKGROUND = UiTone.RAISED.color.withAlpha(0x33);
    public static final UiColor SECTION_BORDER_LIGHT = UiTone.EDGE.color.withAlpha(0x55);
    public static final UiColor SECTION_BORDER_DARK =
            UiTone.SHADOW.color.withAlpha(0x55);
    public static final UiColor SECTION_TITLE_TEXT = UiTone.ACCENT.color;

    public static final UiColor PRIMARY_TEXT = UiTone.TEXT.color;
    public static final UiColor MUTED_TEXT = UiTone.MUTED.color;
    public static final UiColor DISABLED_TEXT = UiTone.DISABLED_TEXT.color;
    public static final UiColor READY_TEXT = UiTone.OK.color;
    public static final UiColor WARNING_TEXT = UiTone.WARN.color;
    public static final UiColor PLACEMENT_WARNING_TEXT = UiTone.WARN.color;
    public static final UiColor INFO_TEXT = UiTone.INFO.color;

    public static final UiColor STATUS_BACKGROUND = UiTone.WELL.color.withAlpha(0x66);
    public static final UiColor STATUS_BORDER_LIGHT = UiTone.EDGE.color.withAlpha(0x44);
    public static final UiColor DISABLED_FIELD_OVERLAY =
            UiTone.SHADOW.color.withAlpha(0x55);

    public static final UiColor PRIMARY_ACTION_BACKGROUND =
            UiTone.SELECTED.color.withAlpha(0xCC);
    public static final UiColor PRIMARY_ACTION_BORDER = UiTone.ACCENT.color;

    public static final UiColor FIELD_BACKGROUND = UiTone.INPUT.color.withAlpha(0xAA);
    public static final UiColor FIELD_DISABLED_BACKGROUND =
            UiTone.DISABLED.color.withAlpha(0xAA);
    public static final UiColor FIELD_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor FIELD_BORDER_DARK = UiTone.SHADOW.color;

    private BlueprintWindowStyle() {
    }

    public static UiColor captureState(boolean complete) {
        return complete ? READY_TEXT : WARNING_TEXT;
    }

    public static UiColor axisLabel(boolean enabled) {
        return enabled ? MUTED_TEXT : DISABLED_TEXT;
    }

    public static UiColor fieldBackground(boolean enabled) {
        return enabled ? FIELD_BACKGROUND : FIELD_DISABLED_BACKGROUND;
    }
}
