package com.gtnhrts.ui.kit.theme;

/**
 * RTS 悬停说明追加行的语义色板。
 *
 * <p>Minecraft 原生 Tooltip 仍负责物品与主标题背景；本类只负责紧随其后的
 * 可执行、错误、数量和普通说明文字，不拥有 Tooltip 布局或内容。</p>
 */
public final class TooltipStyle {
    public static final UiColor ACTION_AVAILABLE = UiTone.OK.color;
    public static final UiColor ERROR = UiTone.DANGER.color;
    public static final UiColor COUNT = UiTone.TEXT.color;
    public static final UiColor DETAIL = UiTone.SECONDARY.color;

    public static UiColor craftChoice(boolean craftable) {
        return craftable ? ACTION_AVAILABLE : ERROR;
    }

    private TooltipStyle() {
    }
}
