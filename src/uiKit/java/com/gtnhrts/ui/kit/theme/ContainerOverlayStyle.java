package com.gtnhrts.ui.kit.theme;

/**
 * 原版容器上方 RTS 储存/合成 Overlay 的共享语义色板。
 *
 * <p>该 Overlay 不属于 {@code BuilderScreen}，但仍是活动生产入口。这里仅接管颜色状态，
 * 不拥有容器生命周期、JEI 交互、物品绘制或网络动作。</p>
 */
public final class ContainerOverlayStyle {
    public static final UiColor INVENTORY_HOME_BACKGROUND =
            UiTone.BACKGROUND.color.withAlpha(0xCC);
    public static final UiColor INVENTORY_HOME_TEXT = UiTone.TEXT.color;
    public static final UiColor SEARCH_IDLE = UiTone.INPUT.color.withAlpha(0xAA);
    public static final UiColor SEARCH_FOCUSED = UiTone.FOCUSED_INPUT.color.withAlpha(0xAA);
    public static final UiColor SEARCH_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor SEARCH_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor SEARCH_TEXT = UiTone.TEXT.color;
    public static final UiColor SEARCH_CLEAR_BACKGROUND =
            UiTone.RAISED.color.withAlpha(0xAA);
    public static final UiColor SEARCH_CLEAR_EMPTY = UiTone.MUTED.color.withAlpha(0x88);

    public static final UiColor WINDOW_BACKGROUND = UiTone.PANEL.color.withAlpha(0xF0);
    public static final UiColor WINDOW_BORDER_LIGHT = UiTone.EDGE.color;
    public static final UiColor WINDOW_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor WINDOW_TITLE = RtsMainlineTheme.WINDOW_TITLE;
    public static final UiColor WINDOW_TITLE_TEXT = RtsMainlineTheme.WINDOW_TITLE_TEXT;

    public static final UiColor MINI_BUTTON_BACKGROUND =
            UiTone.RAISED.color.withAlpha(0xAA);
    public static final UiColor BUTTON_IDLE = UiTone.RAISED.color.withAlpha(0xAA);
    public static final UiColor BUTTON_HOVER = UiTone.HOVER.color.withAlpha(0xAA);
    public static final UiColor BUTTON_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor BUTTON_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor BUTTON_TEXT = UiTone.TEXT.color;

    public static final UiColor SHIFT_IMPORT_IDLE =
            UiTone.OK_FILL.color.withAlpha(0xCC);
    public static final UiColor SHIFT_IMPORT_HOVER =
            UiTone.OK_HOVER.color.withAlpha(0xCC);
    public static final UiColor SHIFT_IMPORT_BORDER_LIGHT = UiTone.OK_EDGE.color;
    public static final UiColor SHIFT_IMPORT_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor REFRESH_RUNNING = UiTone.SELECTED.color.withAlpha(0xAA);

    public static final UiColor INFO_CLOSE_BACKGROUND =
            UiTone.HOVER.color.withAlpha(0xCC);
    public static final UiColor INFO_CLOSE_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor INFO_BODY_TEXT = UiTone.SECONDARY.color;

    public static final UiColor PAGE_BACKGROUND = UiTone.PANEL.color.withAlpha(0xAA);
    public static final UiColor PAGE_TEXT = UiTone.TEXT.color;
    public static final UiColor STORAGE_SLOT = UiTone.WELL.color.withAlpha(0xAA);
    public static final UiColor STORAGE_COUNT = UiTone.COUNT.color;
    public static final UiColor RETURN_SLOT = UiTone.OK_FILL.color.withAlpha(0xAA);
    public static final UiColor RETURN_BORDER_LIGHT = UiTone.OK_EDGE.color;
    public static final UiColor RETURN_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor RETURN_COUNT = UiTone.COUNT_OK.color;
    public static final UiColor RETURN_EMPTY_TEXT = UiTone.MUTED.color;

    public static final UiColor QUICK_SLOT_FILLED = UiTone.PANEL.color.withAlpha(0xAA);
    public static final UiColor QUICK_SLOT_EMPTY = UiTone.WELL.color.withAlpha(0xAA);
    public static final UiColor QUICK_SLOT_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor QUICK_SLOT_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor QUICK_SLOT_SELECTED =
            UiTone.ACCENT.color.withAlpha(0x33);
    public static final UiColor QUICK_SLOT_EMPTY_TEXT = UiTone.MUTED.color;

    public static final UiColor TOOLTIP_COUNT = UiTone.SECONDARY.color;
    public static final UiColor TOOLTIP_CRAFTABLE = UiTone.OK.color;
    public static final UiColor TOOLTIP_MISSING = UiTone.DANGER.color;

    private ContainerOverlayStyle() {
    }

    public static UiColor searchBackground(boolean focused) {
        return focused ? SEARCH_FOCUSED : SEARCH_IDLE;
    }

    public static UiColor controlBackground(boolean active) {
        return active ? BUTTON_HOVER : BUTTON_IDLE;
    }

    public static UiColor shiftImportBackground(boolean enabled, boolean hovered) {
        if (!enabled) {
            return controlBackground(hovered);
        }
        return hovered ? SHIFT_IMPORT_HOVER : SHIFT_IMPORT_IDLE;
    }

    public static UiColor refreshBackground(boolean running, boolean hovered) {
        return running ? REFRESH_RUNNING : controlBackground(hovered);
    }
}
