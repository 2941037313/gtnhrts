package com.gtnhrts.ui.kit.theme;

/**
 * 底栏热栏、空手槽、固定槽与翻页槽共享的语义色板。
 *
 * <p>本类只表达槽位状态，不读取物品、鼠标或控制器状态。生产绘制和离屏预览都必须从这里
 * 取得颜色，避免两条路径逐渐形成不同的选中、悬停与空槽视觉。</p>
 */
public final class BottomPanelToolStyle {
    public static final UiColor HOTBAR_IDLE_BACKGROUND =
            UiTone.WELL.color.withAlpha(0xAA);
    public static final UiColor HOTBAR_SELECTED_BACKGROUND =
            UiTone.SELECTED.color.withAlpha(0xCC);
    public static final UiColor EMPTY_HAND_IDLE_BACKGROUND =
            UiTone.PANEL.color.withAlpha(0xB0);
    public static final UiColor EMPTY_HAND_SELECTED_BACKGROUND =
            UiTone.SELECTED.color.withAlpha(0xCC);
    public static final UiColor HOTBAR_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor EMPTY_HAND_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor PIN_BORDER_LIGHT = UiTone.ACCENT_EDGE.color;
    public static final UiColor BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor PIN_EMPTY_BACKGROUND = UiTone.WELL.color.withAlpha(0xAA);
    public static final UiColor PIN_FILLED_BACKGROUND =
            UiTone.PANEL.color.withAlpha(0xAA);
    public static final UiColor PIN_PAGER_OVERLAY = UiTone.SHADOW.color.withAlpha(0xAA);
    public static final UiColor SELECTED_OVERLAY = UiTone.ACCENT.color.withAlpha(0x33);
    public static final UiColor HOVER_OVERLAY = UiTone.WHITE.color.withAlpha(0x22);
    public static final UiColor EMPTY_HAND_MARK = UiTone.MUTED.color;
    public static final UiColor PIN_PAGER_TEXT = UiTone.TEXT.color;
    public static final UiColor PIN_INDEX_TEXT = UiTone.MUTED.color;
    public static final UiColor PIN_COUNT_AVAILABLE = UiTone.COUNT_OK.color;
    public static final UiColor PIN_COUNT_EMPTY = UiTone.COUNT_DANGER.color;

    private BottomPanelToolStyle() {
    }

    public static UiColor hotbarBackground(boolean emptyHand, boolean selected) {
        if (emptyHand) {
            return selected ? EMPTY_HAND_SELECTED_BACKGROUND : EMPTY_HAND_IDLE_BACKGROUND;
        }
        return selected ? HOTBAR_SELECTED_BACKGROUND : HOTBAR_IDLE_BACKGROUND;
    }

    public static UiColor hotbarBorderLight(boolean emptyHand) {
        return emptyHand ? EMPTY_HAND_BORDER_LIGHT : HOTBAR_BORDER_LIGHT;
    }

    public static UiColor pinBackground(boolean filled) {
        return filled ? PIN_FILLED_BACKGROUND : PIN_EMPTY_BACKGROUND;
    }

    public static UiColor pinCount(long amount) {
        return amount > 0L ? PIN_COUNT_AVAILABLE : PIN_COUNT_EMPTY;
    }
}
