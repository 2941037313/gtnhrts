package com.gtnhrts.ui.kit.theme;

/**
 * 独立 RTS 页面（不属于浮窗层）的共享语义色板。
 *
 * <p>该类只保存页面、顶/底栏和信息行颜色；Screen 生命周期、按钮和业务状态仍由
 * 各平台页面拥有。首页状态方法避免生产层重新拼接成功、警告和缺失三套颜色。</p>
 */
public final class StandaloneScreenStyle {
    public static final UiColor PAGE_BACKGROUND = UiTone.BACKGROUND.color;
    public static final UiColor BAR_BACKGROUND = UiTone.TITLE.color;
    public static final UiColor BAR_DIVIDER = UiTone.BORDER.color;
    public static final UiColor TITLE_TEXT = RtsMainlineTheme.BUTTON_TEXT;

    public static final UiColor INFO_ROW_BACKGROUND = UiTone.PANEL.color;
    public static final UiColor INFO_ROW_DIVIDER = UiTone.BORDER.color;
    public static final UiColor INFO_LABEL = UiTone.SECONDARY.color;
    public static final UiColor INFO_VALUE = UiTone.TEXT.color;
    public static final UiColor INFO_DIMENSION = UiTone.INFO.color;
    public static final UiColor INFO_EMPTY = UiTone.MUTED.color;
    public static final UiColor INFO_RADIUS = UiTone.WARN.color;
    public static final UiColor SECTION_TEXT = UiTone.TEXT.color;
    public static final UiColor SCROLLBAR_TRACK = UiTone.SHADOW.color.withAlpha(0x66);
    public static final UiColor STATUS_ENABLED = UiTone.OK.color;
    public static final UiColor STATUS_DISABLED = UiTone.MUTED.color;
    public static final UiColor WARNING_TEXT = UiTone.WARN.color;
    public static final UiColor WARNING_BACKGROUND = UiTone.WARN_FILL.color;
    public static final UiColor WARNING_DIVIDER = UiTone.WARN.color;
    public static final UiColor INPUT_BORDER_LIGHT = UiTone.EDGE.color;
    public static final UiColor INPUT_BACKGROUND = UiTone.INPUT.color;
    public static final UiColor INPUT_TEXT = UiTone.TEXT.color;
    public static final UiColor INPUT_CURSOR = UiTone.ACCENT.color;

    public static UiColor progressionStatus(boolean enabled) {
        return enabled ? STATUS_ENABLED : STATUS_DISABLED;
    }

    public static UiColor homeStatus(boolean coolingDown) {
        return coolingDown ? WARNING_TEXT : INFO_VALUE;
    }

    private StandaloneScreenStyle() {
    }
}
