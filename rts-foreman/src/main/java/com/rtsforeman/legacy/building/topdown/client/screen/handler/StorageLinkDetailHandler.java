package com.rtsforeman.legacy.building.topdown.client.screen.handler;

import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.client.screen.panel.RtsWindowPanel;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen;
import com.rtsforeman.legacy.building.topdown.client.screen.storage.LinkedStoragePanel;
import com.rtsforeman.legacy.building.topdown.client.screen.topbar.TopBarPanel;
import com.rtsforeman.legacy.building.topdown.client.screen.topbar.TopBarTypes;
import com.rtsforeman.legacy.building.topdown.client.screen.canvas.MinecraftUiCanvas;
import com.rtsforeman.legacy.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.rtsforeman.legacy.ui.core.geometry.UiRect;
import com.rtsforeman.legacy.ui.kit.canvas.UiChromeRenderer;
import com.rtsforeman.legacy.ui.kit.theme.StorageLinkDetailStyle;
import com.rtsforeman.legacy.building.topdown.platform.math.MathHelper;
import net.minecraft.util.IChatComponent;
import net.minecraft.util.ChatComponentText;

import static com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreenConstants.*;

/**
 * 处理存储绑定详情操作栏（悬停顶部栏 LINK 按钮时展开的扩展操作条）的渲染与点击交互。
 * <p>
 * 由屏幕的渲染与点击分发方法持有并调用。
 */
public final class StorageLinkDetailHandler extends RtsWindowPanel {

    private final TopBarPanel topBarPanel;
    private final LinkedStoragePanel linkedStoragePanel;
    private String actionLabel = "";

    public StorageLinkDetailHandler(
            BuilderScreen screen,
            ClientRtsController controller,
            TopBarPanel topBarPanel,
            LinkedStoragePanel linkedStoragePanel) {
        this.screen = screen;
        this.controller = controller;
        this.topBarPanel = topBarPanel;
        this.linkedStoragePanel = linkedStoragePanel;
        this.draggable = false;
        this.resizable = false;
        this.closable = false;
    }

    // ===== 渲染 =====

    /**
     * 更新顶部栏 LINK 按钮下方的轻量下拉窗口。
     * 该面板为临时浮层：位置始终跟随按钮，不会将坐标记录为用户自定义布局偏好。
     */
    public void updateVisibility(int mouseX, int mouseY) {
        TopBarTypes.TopBarButtonLayout linkButton = findTopBarButton(TopBarTypes.TopBarButtonId.LINK);
        if (linkButton == null || !isVisible(mouseX, mouseY, linkButton)) {
            setOpen(false);
            return;
        }
        this.actionLabel = screen.text("screen.rtsbuilding.storage_links.action");
        int w = actionW(linkButton, this.actionLabel);
        int x = actionX(linkButton, this.actionLabel);
        int y = actionY();
        setTransientBounds(x, y, w, STORAGE_LINK_DETAIL_ACTION_H);
        setOpen(true);
    }

    @Override
    protected void renderContent(LegacyGuiGraphics g, int mouseX, int mouseY, float partialTick) {
        boolean hovered = isInsideWindow(mouseX, mouseY);
        int x = contentX();
        int y = contentY();
        int w = contentWidth();
        UiChromeRenderer.frame(
                new MinecraftUiCanvas(g, screen.font(), screen),
                new UiRect(x, y, w, contentHeight()),
                1.0D,
                StorageLinkDetailStyle.background(hovered),
                StorageLinkDetailStyle.border(hovered),
                StorageLinkDetailStyle.BORDER_DARK);
        g.drawCenteredString(screen.font(),
                screen.font().trimStringToWidth(this.actionLabel, Math.max(8, contentWidth() - 8)),
                contentX() + contentWidth() / 2,
                contentY() + 4,
                StorageLinkDetailStyle.TEXT.toArgb());
    }

    // ===== 点击处理 =====

    /** 处理存储绑定详情操作按钮的点击事件。 */
    @Override
    protected void handleContentClick(double mouseX, double mouseY, int button) {
        this.linkedStoragePanel.openNear(this.windowX, this.windowY + this.windowHeight + 2);
        setOpen(false);
    }

    @Override
    protected IChatComponent getTitle() {
        return new ChatComponentText("");
    }

    @Override
    protected int getDefaultWidth() {
        return 80;
    }

    @Override
    protected int getDefaultHeight() {
        return STORAGE_LINK_DETAIL_ACTION_H;
    }

    @Override
    protected int getMinWindowWidth() {
        return 40;
    }

    @Override
    protected int getMinWindowHeight() {
        return STORAGE_LINK_DETAIL_ACTION_H;
    }

    @Override
    protected int getTitleBarHeight() {
        return 0;
    }

    @Override
    protected int getResizeBorderWidth() {
        return 0;
    }

    @Override
    protected boolean shouldClipContent() {
        return false;
    }

    @Override
    protected void computeDefaultPosition() {
        this.windowX = 4;
        this.windowY = TOP_H + 2;
    }

    // ===== 私有辅助方法 =====

    private TopBarTypes.TopBarButtonLayout findTopBarButton(TopBarTypes.TopBarButtonId id) {
        for (TopBarTypes.TopBarButtonLayout button : this.topBarPanel.buildTopBarButtonLayouts()) {
            if (button.id() == id) {
                return button;
            }
        }
        return null;
    }

    private boolean isVisible(int mouseX, int mouseY, TopBarTypes.TopBarButtonLayout linkButton) {
        String label = screen.text("screen.rtsbuilding.storage_links.action");
        int w = actionW(linkButton, label);
        int x = actionX(linkButton, label);
        int y = actionY();
        int bridgeX = Math.min(linkButton.x(), x);
        int bridgeRight = Math.max(linkButton.x() + linkButton.width(), x + w);
        int bridgeY = 4 + TOP_BUTTON_H;
        int bridgeH = Math.max(0, y - bridgeY);
        return UiRect.contains(linkButton.x(), 4, linkButton.width(), TOP_BUTTON_H, mouseX, mouseY)
                || UiRect.contains(x, y, w, STORAGE_LINK_DETAIL_ACTION_H, mouseX, mouseY)
                || UiRect.contains(bridgeX, bridgeY, bridgeRight - bridgeX, bridgeH, mouseX, mouseY);
    }

    private int actionX(TopBarTypes.TopBarButtonLayout linkButton, String label) {
        int w = actionW(linkButton, label);
        int centered = linkButton.x() + linkButton.width() / 2 - w / 2;
        return MathHelper.clamp(centered, 4, Math.max(4, screen.width - w - 4));
    }

    private int actionY() {
        return TOP_H + 2;
    }

    private int actionW(TopBarTypes.TopBarButtonLayout linkButton, String label) {
        int desired = Math.max(linkButton.width(), screen.font().getStringWidth(label) + 12);
        return Math.min(desired, Math.max(40, screen.width - 8));
    }

}
