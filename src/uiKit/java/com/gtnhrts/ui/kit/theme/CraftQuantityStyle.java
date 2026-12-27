package com.gtnhrts.ui.kit.theme;

/**
 * 合成数量窗口在生产与离屏之间共享的域颜色。
 *
 * <p>这里只保留配方可用/缺料等业务语义；普通按钮、输入框和窗口 chrome 继续
 * 使用全局主线主题。该类不负责布局、文字内容或合成请求。</p>
 */
public final class CraftQuantityStyle {
    public static final UiColor MODAL_SCRIM = new UiColor(0x78000000);
    public static final UiColor DIALOG_BACKGROUND =
            UiTone.BACKGROUND.color.withAlpha(0xEE);
    public static final UiColor CLOSE_BACKGROUND = UiTone.RAISED.color.withAlpha(0xCC);
    public static final UiColor ITEM_LABEL = UiTone.TEXT.color;
    public static final UiColor MUTED_TEXT = UiTone.MUTED.color;
    public static final UiColor SECTION_LABEL = UiTone.SECONDARY.color;
    public static final UiColor OPTIONS_BACKGROUND = UiTone.PANEL.color.withAlpha(0xAA);
    public static final UiColor OPTIONS_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor OPTIONS_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor CRAFTABLE_ROW = UiTone.OK_FILL.color.withAlpha(0xAA);
    public static final UiColor MISSING_ROW = UiTone.DANGER_FILL.color.withAlpha(0xAA);
    public static final UiColor CRAFTABLE_ROW_SELECTED =
            UiTone.OK_HOVER.color.withAlpha(0xCC);
    public static final UiColor MISSING_ROW_SELECTED =
            UiTone.DANGER_HOVER.color.withAlpha(0xCC);
    public static final UiColor ROW_TEXT = UiTone.TEXT.color;
    public static final UiColor CRAFTABLE_BADGE = UiTone.OK.color;
    public static final UiColor MISSING_BADGE = UiTone.DANGER.color;
    public static final UiColor DETAIL = UiTone.SECONDARY.color;
    public static final UiColor DETAIL_MISSING = UiTone.DANGER.color;
    public static final UiColor INPUT_SELECTION = UiTone.SELECTED_HOVER.color;

    private CraftQuantityStyle() {
    }

    public static UiColor rowBackground(boolean craftable, boolean selected) {
        if (selected) {
            return craftable ? CRAFTABLE_ROW_SELECTED : MISSING_ROW_SELECTED;
        }
        return craftable ? CRAFTABLE_ROW : MISSING_ROW;
    }

    public static UiColor badge(boolean craftable) {
        return craftable ? CRAFTABLE_BADGE : MISSING_BADGE;
    }

    public static UiColor detail(boolean missing) {
        return missing ? DETAIL_MISSING : DETAIL;
    }
}
