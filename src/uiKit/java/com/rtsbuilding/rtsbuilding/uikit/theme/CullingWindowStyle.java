package com.rtsbuilding.rtsbuilding.uikit.theme;

/**
 * 范围剔除窗口在生产绘制与离屏回放之间共享的语义色板。
 *
 * <p>本类只描述阶段提示与危险删除按钮的视觉状态，不持有选区、尺寸或删除业务。
 * 这样窗口状态仍归 Core/生产管理器所有，而正式客户端和截图不会各自维护一套近似颜色。</p>
 */
public final class CullingWindowStyle {
    public static final UiColor PRIMARY_TEXT = new UiColor(0xFFE8E9EE);
    public static final UiColor MUTED_TEXT = new UiColor(0xFF9A9CA4);
    public static final UiColor PHASE_TEXT = new UiColor(0xFF22D3EE);
    public static final UiColor DELETE_BACKGROUND = new UiColor(0xFF422226);
    public static final UiColor DELETE_HOVER_BACKGROUND = new UiColor(0xFF582C32);
    public static final UiColor DELETE_BORDER = new UiColor(0xFFE05252);
    public static final UiColor DELETE_HOVER_BORDER = new UiColor(0xFFFF8888);
    public static final UiColor DELETE_DARK_BORDER = new UiColor(0xFF111317);

    private CullingWindowStyle() {
    }

    public static DeleteVisual deleteButton(boolean hovered) {
        return new DeleteVisual(
                hovered ? DELETE_HOVER_BACKGROUND : DELETE_BACKGROUND,
                hovered ? DELETE_HOVER_BORDER : DELETE_BORDER,
                DELETE_DARK_BORDER);
    }

    /** 已解析的删除按钮三层框体颜色，不携带点击或悬停判定。 */
    public static final class DeleteVisual {
        public final UiColor background;
        public final UiColor border;
        public final UiColor darkBorder;

        private DeleteVisual(UiColor background, UiColor border, UiColor darkBorder) {
            this.background = background;
            this.border = border;
            this.darkBorder = darkBorder;
        }
    }
}
