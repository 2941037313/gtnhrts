package com.gtnhrts.ui.kit.theme;

/**
 * AI 教程问答窗口的语义颜色。
 *
 * <p>本类只定义聊天记录、状态提示和输入区域的视觉角色，不持有网络、会话或
 * Minecraft 渲染状态。生产窗口和无头预览应共同消费这些 token，避免把新窗口
 * 重新变成散落 ARGB 常量的主题孤岛。</p>
 */
public final class AiChatStyle {
    public static final UiColor LIMIT_TEXT = UiTone.MUTED.color;
    public static final UiColor TRANSCRIPT_BACKGROUND =
            UiTone.WELL.color.withAlpha(0xB8);
    public static final UiColor WELCOME_TEXT = UiTone.TEXT.color;
    public static final UiColor PLAYER_TEXT = UiTone.ACCENT.color;
    public static final UiColor AI_TEXT = UiTone.INFO.color;
    public static final UiColor ERROR_TEXT = UiTone.DANGER.color;
    public static final UiColor WARNING_TEXT = UiTone.WARN.color;
    public static final UiColor SUCCESS_TEXT = UiTone.OK.color;

    private AiChatStyle() {
    }
}
