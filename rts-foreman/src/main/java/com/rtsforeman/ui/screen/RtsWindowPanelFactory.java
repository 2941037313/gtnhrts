package com.rtsforeman.ui.screen;

import com.cleanroommc.modularui.api.drawable.IDrawable;
import com.cleanroommc.modularui.api.drawable.IKey;
import com.cleanroommc.modularui.drawable.Rectangle;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.widget.Widget;
import com.cleanroommc.modularui.widgets.ButtonWidget;
import com.cleanroommc.modularui.widgets.TextWidget;
import com.rtsforeman.ui.host.WindowRequest;
import com.rtsforeman.ui.theme.UiTheme;
import com.rtsforeman.view.UiViewModel;

/**
 * Builds the main {@code ModularPanel} for an {@link RtsWindowScreen}.
 *
 * <p>Stage A has one window kind, {@link WindowRequest.Kind#PREVIEW}: a fixed-size deep-teal panel
 * showing the title, a placeholder icon block, a content card filled from
 * {@link UiViewModel#demo()}, a footer hint and a 「关闭」 button. All positions are plain
 * {@code left/top/width/height} values (no flow layout) so the layout is easy to eyeball.</p>
 *
 * <p>Only MUI2 2.3.99 APIs verified with {@code javap} are used:
 * {@code ModularPanel(String)}, {@code size/left/top/width/height/child/background/overlay},
 * {@code Rectangle().color(int).hollow(float)}, {@code TextWidget(String).color/scale},
 * {@code Widget().background}, {@code ButtonWidget().background/hoverBackground/overlay/onMousePressed},
 * {@code IKey.str(String).color(int)}, {@code ModularScreen.close(boolean)}.</p>
 *
 * <p>Colours come from {@link UiTheme} (ARGB ints, the same palette as the HUD): deep teal glass
 * background, thin cyan border, warm accent title, light text and muted hint/footer.</p>
 */
public final class RtsWindowPanelFactory {

    /** Padding from the panel edge to content. */
    private static final int PAD = 16;

    private RtsWindowPanelFactory() {}

    /**
     * Build the preview panel for {@code request}. {@code screen} is only captured by the close
     * button's callback (it is not dereferenced while the screen is still under construction).
     */
    public static ModularPanel build(RtsWindowScreen screen, WindowRequest request) {
        WindowRequest req = request == null
            ? WindowRequest.preview(
                WindowRequest.DEFAULT_PREVIEW_TITLE,
                WindowRequest.DEFAULT_PREVIEW_WIDTH,
                WindowRequest.DEFAULT_PREVIEW_HEIGHT)
            : request;
        int width = req.width;
        int height = req.height;
        int innerWidth = width - PAD * 2;

        // Deep teal glass fill with a thin cyan outline; MUI2 centres the main panel on screen.
        ModularPanel panel = new ModularPanel(req.id).size(width, height);
        // Skip MUI2's themed panel / hover textures: our own deep-teal fill is the whole look.
        panel.disableThemeBackground(true);
        panel.disableHoverThemeBackground(true);
        panel.background(new Rectangle().color(UiTheme.BG));
        panel.overlay(new Rectangle().color(UiTheme.BORDER)
            .hollow(1.0F));

        // ---- header: placeholder icon block + title + subtitle -------------------------------
        Widget<?> icon = new Widget();
        icon.disableThemeBackground(true);
        icon.disableHoverThemeBackground(true);
        icon.background(new Rectangle().color(UiTheme.ACCENT)
            .setCornerRadius(4));
        icon.left(PAD);
        icon.top(PAD - 2);
        icon.width(32);
        icon.height(32);
        panel.child(icon);

        TextWidget<?> title = text(req.title, PAD + 42, PAD - 3, UiTheme.ACCENT);
        title.scale(1.25F);
        panel.child(title);

        panel.child(text("相机 HUD 与 RTS 窗口 · ModularUI2 预览", PAD + 42, PAD + 16, UiTheme.TEXT_DIM));

        panel.child(block(PAD, 56, innerWidth, 1, new Rectangle().color(UiTheme.BORDER)));

        // ---- content card (lighter inner background) ------------------------------------------
        Widget<?> card = new Widget();
        card.disableThemeBackground(true);
        card.disableHoverThemeBackground(true);
        card.background(new Rectangle().color(UiTheme.BG_SOFT));
        card.overlay(new Rectangle().color(UiTheme.BORDER)
            .hollow(1.0F));
        card.left(PAD);
        card.top(66);
        card.width(innerWidth);
        card.height(88);
        panel.child(card);

        UiViewModel view = UiViewModel.demo();
        int rowLeft = PAD + 12;
        int rowTop = 76;
        int rowStep = 17;
        panel.child(text("相机光标：" + (view.cameraActive ? "开启" : "关闭"), rowLeft, rowTop, UiTheme.TEXT));
        panel.child(text("已绑定站点：" + view.stationCount, rowLeft, rowTop + rowStep, UiTheme.TEXT));
        panel.child(text("当前目标：" + view.targetLabel, rowLeft, rowTop + rowStep * 2, UiTheme.TEXT));
        panel.child(text("目标坐标：" + view.targetPos, rowLeft, rowTop + rowStep * 3, UiTheme.TEXT_DIM));

        // ---- hint + footer -------------------------------------------------------------------
        panel.child(text(view.hint, PAD, 162, UiTheme.TEXT_MUTED));
        panel.child(text("演示数据 · 按 ESC 或点击「关闭」返回", PAD, 180, UiTheme.TEXT_FAINT));

        // ---- 「关闭」 button: closes the ModularUI2 screen (fires onClose -> host clears state) --
        ButtonWidget<?> close = new ButtonWidget();
        close.disableThemeBackground(true);
        close.disableHoverThemeBackground(true);
        close.background(
            new Rectangle().color(UiTheme.BG_SOFT),
            new Rectangle().color(UiTheme.BORDER)
                .hollow(1.0F));
        close.hoverBackground(
            new Rectangle().color(UiTheme.HOVER_BG),
            new Rectangle().color(UiTheme.ACCENT)
                .hollow(1.0F));
        close.overlay(
            IKey.str("关闭")
                .color(UiTheme.TEXT));
        close.width(64);
        close.height(18);
        close.left(width - PAD - 64);
        close.top(height - 14 - 18);
        close.onMousePressed(button -> {
            // ButtonWidget fires this for every mouse button; only the primary button closes.
            if (button != 0) return false;
            // close(true) -> MCHelper.closeScreen() -> Minecraft.displayGuiScreen(null)
            // -> MUI2 GuiOpenEvent -> PanelManager.closeScreen() -> RtsWindowScreen.onClose().
            screen.close(true);
            return true;
        });
        panel.child(close);

        return panel;
    }

    /** Single-line text widget at absolute coordinates; default text width/height are kept. */
    private static TextWidget<?> text(String value, int left, int top, int color) {
        TextWidget<?> widget = new TextWidget(value == null ? "" : value);
        widget.color(color);
        widget.left(left);
        widget.top(top);
        return widget;
    }

    /** Plain coloured block (divider, icon, ...) at absolute coordinates. */
    private static Widget<?> block(int left, int top, int width, int height, IDrawable background) {
        Widget<?> widget = new Widget();
        widget.disableThemeBackground(true);
        widget.disableHoverThemeBackground(true);
        widget.background(background);
        widget.left(left);
        widget.top(top);
        widget.width(width);
        widget.height(height);
        return widget;
    }
}
