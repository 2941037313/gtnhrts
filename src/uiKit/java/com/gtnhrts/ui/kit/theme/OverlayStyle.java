package com.gtnhrts.ui.kit.theme;

/**
 * RTS 顶层提示、扫描进度与伤害闪烁共用的语义色板。
 *
 * <p>本类不依赖网络阶段常量，也不拥有弹窗位置和进度计算；生产适配层只需把
 * “错误、不可用、完成、运行中”等语义布尔值映射进来。这样弹窗框体、文字和
 * 进度条可以统一换肤，同时不会把游戏状态带进 Kit。</p>
 */
public final class OverlayStyle {
    public static final UiColor HOME_BACKGROUND =
            UiTone.BACKGROUND.color.withAlpha(0xCC);
    public static final UiColor HOME_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor HOME_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor HOME_TITLE = RtsMainlineTheme.BUTTON_TEXT;
    public static final UiColor HOME_AREA = UiTone.TEXT.color;
    public static final UiColor HOME_CONFIRM = UiTone.OK.color;
    public static final UiColor HOME_GUIDE = RtsMainlineTheme.GUIDE_HINT;

    public static final UiColor POPUP_BACKGROUND = UiTone.PANEL.color.withAlpha(0xEE);
    public static final UiColor POPUP_BORDER_LIGHT = RtsMainlineTheme.INPUT_BORDER_LIGHT;
    public static final UiColor POPUP_BORDER_DARK = RtsMainlineTheme.WINDOW_BORDER_DARK;
    public static final UiColor POPUP_TITLE = RtsMainlineTheme.WINDOW_TITLE_TEXT;
    public static final UiColor STATUS_NORMAL = UiTone.SECONDARY.color;
    public static final UiColor STATUS_UNAVAILABLE = RtsMainlineTheme.GUIDE_HINT;
    public static final UiColor STATUS_ERROR = UiTone.DANGER.color;

    public static final UiColor PROGRESS_TRACK = UiTone.WELL.color.withAlpha(0xAA);
    public static final UiColor PROGRESS_RUNNING = UiTone.ACCENT.color;
    public static final UiColor PROGRESS_COMPLETE = UiTone.OK.color;
    public static final UiColor PROGRESS_ERROR = UiTone.DANGER.color;
    public static final UiColor PROGRESS_BORDER_LIGHT = UiTone.BORDER.color;
    public static final UiColor PROGRESS_BORDER_DARK = UiTone.SHADOW.color;
    public static final UiColor CURSOR_LINE = UiTone.TEXT.color;
    public static final UiColor CURSOR_TRANSPARENT = RtsMainlineTheme.TRANSPARENT;

    public static UiColor questStatus(boolean error, boolean unavailable) {
        if (error) {
            return STATUS_ERROR;
        }
        return unavailable ? STATUS_UNAVAILABLE : STATUS_NORMAL;
    }

    public static UiColor questProgress(boolean error, boolean complete) {
        if (error) {
            return PROGRESS_ERROR;
        }
        return complete ? PROGRESS_COMPLETE : PROGRESS_RUNNING;
    }

    public static UiColor storageProgress(boolean running) {
        return running ? PROGRESS_RUNNING : PROGRESS_COMPLETE;
    }

    /** 保留历史上最高 50% 不透明度的红色伤害闪烁。 */
    public static UiColor damageFlash(double visibility) {
        if (Double.isNaN(visibility) || Double.isInfinite(visibility)) {
            throw new IllegalArgumentException("visibility must be finite");
        }
        double clamped = Math.max(0.0D, Math.min(1.0D, visibility));
        return UiColor.argb((int) (clamped * 128.0D), 255, 0, 0);
    }

    private OverlayStyle() {
    }
}
