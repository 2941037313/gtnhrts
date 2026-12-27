package com.gtnhrts.ui.kit.theme;

/**
 * 底栏合成入口与远程 GUI 绑定槽的共享语义色板。
 *
 * <p>颜色按“合成入口悬停、空绑定、已有绑定、等待世界绑定”命名。生产 renderer 与离屏预览
 * 共同读取这些状态，不再各自复制 ARGB；本类不决定布局、文本或点击动作。</p>
 */
public final class BottomPanelCraftDockStyle {
    public static final UiColor CRAFT_IDLE = UiTone.RAISED.color.withAlpha(0xAA);
    public static final UiColor CRAFT_HOVER =
            UiTone.SELECTED_HOVER.color.withAlpha(0xCC);
    public static final UiColor CRAFT_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor CRAFT_BORDER_DARK = UiTone.SHADOW.color;

    public static final UiColor SLOT_EMPTY = UiTone.WELL.color.withAlpha(0xAA);
    public static final UiColor SLOT_BOUND = UiTone.OK_FILL.color.withAlpha(0xAA);
    public static final UiColor SLOT_PENDING = UiTone.WARN_FILL.color.withAlpha(0xCC);
    public static final UiColor SLOT_EMPTY_HOVER = UiTone.HOVER.color.withAlpha(0xBB);
    public static final UiColor SLOT_BOUND_HOVER =
            UiTone.OK_HOVER.color.withAlpha(0xBB);
    public static final UiColor SLOT_PENDING_HOVER =
            UiTone.WARN_HOVER.color.withAlpha(0xDD);
    public static final UiColor SLOT_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor SLOT_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor BIND_CURSOR_BORDER_LIGHT = UiTone.ACCENT.color;
    public static final UiColor TEXT = UiTone.TEXT.color;

    private BottomPanelCraftDockStyle() {
    }

    public static UiColor craftBackground(boolean hovered) {
        return hovered ? CRAFT_HOVER : CRAFT_IDLE;
    }

    public static UiColor slotBackground(boolean pending, boolean bound, boolean hovered) {
        if (pending) {
            return hovered ? SLOT_PENDING_HOVER : SLOT_PENDING;
        }
        if (bound) {
            return hovered ? SLOT_BOUND_HOVER : SLOT_BOUND;
        }
        return hovered ? SLOT_EMPTY_HOVER : SLOT_EMPTY;
    }
}
