package com.gtnhrts.ui.kit.theme;

import com.gtnhrts.ui.core.blueprint.BlueprintMaterialUiState;

/** 蓝图命名与材料窗口在生产/离屏间共享的业务色板。 */
public final class BlueprintDialogStyle {
    public static final UiColor PRIMARY_TEXT = UiTone.TEXT.color;
    public static final UiColor LABEL_TEXT = UiTone.SECONDARY.color;
    public static final UiColor CAPTURE_TEXT = UiTone.ACCENT.color;
    public static final UiColor CURRENT_NAME_TEXT = UiTone.TEXT.color;
    public static final UiColor READY = UiTone.OK.color;
    public static final UiColor WARNING = UiTone.WARN.color;
    public static final UiColor MISSING = UiTone.DANGER.color;
    public static final UiColor INPUT_BACKGROUND = UiTone.INPUT.color.withAlpha(0xDD);
    public static final UiColor INPUT_BORDER = UiTone.BORDER.color;
    public static final UiColor DARK_BORDER = UiTone.SHADOW.color;
    public static final UiColor LIST_BACKGROUND = UiTone.WELL.color.withAlpha(0x99);
    public static final UiColor LIST_BORDER = UiTone.BORDER.color;
    public static final UiColor ROW_HOVER = UiTone.HOVER.color.withAlpha(0x66);
    public static final UiColor MISSING_ICON_BACKGROUND =
            UiTone.DANGER_FILL.color.withAlpha(0xAA);
    public static final UiColor MISSING_ICON_BORDER = UiTone.DANGER.color;
    public static final UiColor MISSING_ICON_TEXT = UiTone.DANGER.color;
    public static final UiColor SCROLL_TRACK = UiTone.SHADOW.color.withAlpha(0x66);
    public static final UiColor SCROLL_THUMB = UiTone.ACCENT.color;
    public static final UiColor BUTTON_BACKGROUND = UiTone.RAISED.color.withAlpha(0xAA);
    public static final UiColor BUTTON_HOVER_BACKGROUND =
            UiTone.HOVER.color.withAlpha(0xCC);
    public static final UiColor BUTTON_ACTIVE_BACKGROUND =
            UiTone.SELECTED.color.withAlpha(0xCC);
    public static final UiColor BUTTON_BORDER = UiTone.BORDER.color;
    public static final UiColor BUTTON_DARK_BORDER = UiTone.SHADOW.color;

    private BlueprintDialogStyle() {
    }

    public static UiColor materialTone(BlueprintMaterialUiState.Tone tone) {
        if (tone == BlueprintMaterialUiState.Tone.MISSING) {
            return MISSING;
        }
        if (tone == BlueprintMaterialUiState.Tone.READY) {
            return READY;
        }
        return WARNING;
    }
}
