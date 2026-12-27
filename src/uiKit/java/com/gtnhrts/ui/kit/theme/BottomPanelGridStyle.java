package com.gtnhrts.ui.kit.theme;

/**
 * 底栏物品网格在生产与离屏预览之间共享的语义主题。
 *
 * <p>每种网格只声明槽位背景、边框、选中态和数量文字。这里不区分真实物品栈，
 * 也不拥有 hover、点击或分页状态。</p>
 */
public final class BottomPanelGridStyle {
    public static final Visual STORAGE = new Visual(
            UiTone.WELL.color.withAlpha(0xAA), UiTone.BORDER.color, UiTone.SHADOW.color,
            UiTone.OK.color.withAlpha(0x33), UiTone.COUNT_WARN.color);
    public static final Visual CREATIVE = new Visual(
            UiTone.INPUT.color.withAlpha(0xAA), UiTone.BORDER.color, UiTone.SHADOW.color,
            UiTone.OK.color.withAlpha(0x33), UiTone.COUNT.color);
    public static final Visual RECENT = new Visual(
            UiTone.PANEL.color.withAlpha(0xAA), UiTone.BORDER.color, UiTone.SHADOW.color,
            RtsMainlineTheme.TRANSPARENT, UiTone.COUNT.color);
    public static final Visual FLUID = new Visual(
            UiTone.OK_FILL.color.withAlpha(0xAA), UiTone.OK_EDGE.color, UiTone.SHADOW.color,
            UiTone.ACCENT.color.withAlpha(0x33), UiTone.COUNT_FLUID.color);

    public static final UiColor RECENT_FLUID_COUNT = UiTone.COUNT_FLUID.color;
    public static final UiColor SELECTED_HOVER = UiTone.ACCENT.color.withAlpha(0x33);
    public static final UiColor HOVER = UiTone.WHITE.color.withAlpha(0x22);
    public static final UiColor EMPTY_TITLE = UiTone.TEXT.color;
    public static final UiColor EMPTY_DETAIL = UiTone.MUTED.color;

    private BottomPanelGridStyle() {
    }

    public static final class Visual {
        public final UiColor background;
        public final UiColor borderLight;
        public final UiColor borderDark;
        public final UiColor selectedOverlay;
        public final UiColor countText;

        private Visual(UiColor background, UiColor borderLight, UiColor borderDark,
                       UiColor selectedOverlay, UiColor countText) {
            this.background = background;
            this.borderLight = borderLight;
            this.borderDark = borderDark;
            this.selectedOverlay = selectedOverlay;
            this.countText = countText;
        }
    }
}
