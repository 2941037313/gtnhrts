package com.rtsforeman.legacy.building.topdown.client.screen.standalone;


import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.client.record.CraftableEntry;
import com.rtsforeman.legacy.building.topdown.client.screen.blueprint.*;
import com.rtsforeman.legacy.building.topdown.client.screen.culling.RtsCullingClientState;
import com.rtsforeman.legacy.building.topdown.client.screen.handler.ScreenShapeController;
import com.rtsforeman.legacy.building.topdown.client.screen.handler.StorageLinkDetailHandler;
import com.rtsforeman.legacy.building.topdown.client.screen.interaction.InteractionTypes;
import com.rtsforeman.legacy.building.topdown.client.screen.mode.PlacedBlockRotationHandles;
import com.rtsforeman.legacy.building.topdown.client.screen.mode.PlacementStateWheel;
import com.rtsforeman.legacy.building.topdown.client.screen.overlay.LeftDockedTooltipRenderer;
import com.rtsforeman.legacy.building.topdown.client.screen.overlay.PlayerStatusRenderer;
import com.rtsforeman.legacy.building.topdown.client.screen.overlay.RtsScreenOverlayRenderer;
import com.rtsforeman.legacy.building.topdown.client.screen.panel.RtsFloatingWindowLayer;
import com.rtsforeman.legacy.building.topdown.client.screen.quickbuild.BuildShape;
import com.rtsforeman.legacy.building.topdown.client.screen.quickbuild.QuickBuildMode;
import com.rtsforeman.legacy.building.topdown.client.screen.quickbuild.QuickBuildPanel;
import com.rtsforeman.legacy.building.topdown.client.screen.shape.ShapeDataRecords;
import com.rtsforeman.legacy.building.topdown.client.screen.topbar.TopBarTypes;
import com.rtsforeman.legacy.building.topdown.client.screen.workflow.RtsBlueprintResumePanel;
import com.rtsforeman.legacy.building.topdown.client.screen.workflow.RtsResumePlacementPanel;
import com.rtsforeman.legacy.building.topdown.client.state.RtsScreenUiStateManager;
import com.rtsforeman.legacy.building.topdown.common.build.BuilderMode;
import com.rtsforeman.legacy.building.topdown.common.shape.model.ShapeFillMode;
import com.rtsforeman.legacy.building.topdown.server.plugin.BuiltInRtsPluginCatalog;
import com.rtsforeman.legacy.building.topdown.client.input.overlay.LegacyGuiGraphics;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.item.ItemStack;
import com.rtsforeman.legacy.building.topdown.platform.math.EnumFacing;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import com.rtsforeman.legacy.building.topdown.platform.math.RayTraceResult;
import com.rtsforeman.legacy.building.topdown.platform.math.Vec3d;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.ChatComponentTranslation;
import cpw.mods.fml.common.Loader;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import java.util.List;

import static com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreenConstants.*;

/**
 * RTS 主屏幕的顶层编排壳。
 *
 * <p>这里只保留 Screen 边界、构造装配、缩放入口和稳定公共门面；具体输入、绘制、窗口、
 * 世界动作与查询分别由独立 owner 承担。</p>
 */
public final class BuilderScreen extends BuilderScreenComponentState {

    private static com.rtsforeman.legacy.ui.planner.UnifiedCommandDock.DockTab pendingInitialTab =
            com.rtsforeman.legacy.ui.planner.UnifiedCommandDock.DockTab.WORLD;
    private static com.rtsforeman.legacy.ui.screen.Builder3DHud.Tool pendingInitialTool = null;

    public static void setPendingInitialTab(com.rtsforeman.legacy.ui.planner.UnifiedCommandDock.DockTab tab) {
        pendingInitialTab = tab != null ? tab : com.rtsforeman.legacy.ui.planner.UnifiedCommandDock.DockTab.WORLD;
    }

    static com.rtsforeman.legacy.ui.planner.UnifiedCommandDock.DockTab consumePendingInitialTab() {
        com.rtsforeman.legacy.ui.planner.UnifiedCommandDock.DockTab tab = pendingInitialTab;
        pendingInitialTab = com.rtsforeman.legacy.ui.planner.UnifiedCommandDock.DockTab.WORLD;
        return tab;
    }

    public static void setPendingInitialTool(com.rtsforeman.legacy.ui.screen.Builder3DHud.Tool tool) {
        pendingInitialTool = tool;
    }

    static com.rtsforeman.legacy.ui.screen.Builder3DHud.Tool consumePendingInitialTool() {
        com.rtsforeman.legacy.ui.screen.Builder3DHud.Tool tool = pendingInitialTool;
        pendingInitialTool = null;
        return tool;
    }

    private final BuilderScreenLifecycleOwner lifecycleOwner = new BuilderScreenLifecycleOwner(this);
    private final BuilderScreenPointerActionOwner pointerActionOwner = new BuilderScreenPointerActionOwner(this);
    private final BuilderScreenPointerGestureOwner pointerGestureOwner = new BuilderScreenPointerGestureOwner(this);
    private final BuilderScreenKeyboardActionOwner keyboardActionOwner = new BuilderScreenKeyboardActionOwner(this);
    private final BuilderScreenKeyboardSessionOwner keyboardSessionOwner = new BuilderScreenKeyboardSessionOwner(this);
    private final BuilderScreenRenderOwner renderOwner = new BuilderScreenRenderOwner(this);
    private final BuilderScreenWindowActionOwner windowActionOwner = new BuilderScreenWindowActionOwner(this);
    private final BuilderScreenModeSessionOwner modeSessionOwner = new BuilderScreenModeSessionOwner(this);
    private final BuilderScreenWorldQueryOwner worldQueryOwner = new BuilderScreenWorldQueryOwner(this);
    private final BuilderScreenPreviewQueryOwner previewQueryOwner = new BuilderScreenPreviewQueryOwner(this);

public BuilderScreen(ClientRtsController controller) {
        super(new ChatComponentText("RTS Builder"));
        this.controller = controller;
        BuilderScreenInputHost inputHost =
                new BuilderScreenInputHost(this);
        this.pointerClickRouter = new BuilderScreenPointerClickRouter(
                inputHost, this.placementStateWheel, this.modeWheel);
        this.primaryActionRouter = new BuilderScreenPrimaryActionRouter(
                new BuilderScreenPrimaryActionHost(this),
                this.controller,
                this.bottomPanel,
                this.cullingManager,
                this.shapeController,
                this.cursorPicker);
        this.keyPressRouter = new BuilderScreenKeyPressRouter(
                inputHost, this.placementStateWheel, this.modeWheel);
        this.leftDockedTooltipRenderer =
                new LeftDockedTooltipRenderer(this, this.bottomPanel);
        this.uiStateManager = new RtsScreenUiStateManager(this.controller, this.shapeController, this.quickBuildPanel);
        this.guiScaleCoordinator = new RtsGuiScaleCoordinator(
                () -> this.mc,
                () -> this.width,
                () -> this.height,
                value -> this.width = value,
                value -> this.height = value,
                // 保持 1:1 原生 Minecraft GUI 缩放，使 GTNH 2.9.0 的 NEI 书签栏与物品网格实现像素级对齐。
                () -> 0.0D);
        this.overlayRenderer = new RtsScreenOverlayRenderer(this, this.controller, this.cursorPicker, this.bottomPanel);
        this.playerStatusRenderer = new PlayerStatusRenderer(this);
        this.storageLinkDetailHandler = new StorageLinkDetailHandler(this, this.controller, this.topBarPanel, this.linkedStoragePanel);
        // 精简后的浮动窗口层：仅保留蓝图弹窗（B3）、设置菜单（A11）、快速建造（A5/C1）
        // 以及工作流面板（C4）。已移除旧版隐形剔除面板，确保绝不误吞世界点击与滚轮事件！
        this.floatingWindowLayer = new RtsFloatingWindowLayer(
                this.blueprintWindowPanel,
                this.blueprintMaterialWindowPanel,
                this.blueprintNameWindowPanel,
                this.gearMenuPanel,
                this.quickBuildPanel,
                this.workflowPanel);
        this.scrollRouter = new BuilderScreenScrollRouter(
                inputHost,
                this.controller,
                this.placementStateWheel,
                this.modeWheel,
                this.floatingWindowLayer,
                this.cullingManager,
                this.shapeController,
                this.bottomPanel);
        this.uiStateManager.registerWindowPanel("settings", this.gearMenuPanel);
        this.uiStateManager.registerWindowPanel("blueprints", this.blueprintWindowPanel);
        this.uiStateManager.registerWindowPanel("guide", this.guidePanel);
        this.uiStateManager.registerWindowPanel("ai_chat", this.aiChatPanel);
        this.uiStateManager.registerWindowPanel("linked_storage", this.linkedStoragePanel);
        this.uiStateManager.registerWindowPanel("craft_quantity", this.craftQuantityWindowPanel);
        this.uiStateManager.registerWindowPanel("blueprint_name", this.blueprintNameWindowPanel);
        this.uiStateManager.registerWindowPanel("blueprint_materials", this.blueprintMaterialWindowPanel);
        this.uiStateManager.registerWindowPanel("range_culling", this.cullingPanel);
        this.uiStateManager.registerWindowPanel("workflow", this.workflowPanel);
        this.uiStateManager.registerWindowPanel("resume_placement", this.resumePlacementPanel);
        this.uiStateManager.registerWindowPanel("blueprint_resume", this.blueprintResumePanel);
        // QuickBuildPanel 初始化时会通过 UI Core 快照读取形状填充文案和尺寸状态。
        // 形状控制器因此是面板初始化的前置依赖，必须先绑定 screen/controller。
        this.shapeController.init(this, this.controller);
        this.storageLinkDetailHandler.init(this, this.controller);
        this.guidePanel.init(this, this.controller);
        this.aiChatPanel.init(this, this.controller);
        this.gearMenuPanel.init(this, this.controller);
        this.blueprintWindowPanel.init(this, this.controller);
        this.blueprintNameWindowPanel.init(this, this.controller);
        this.blueprintMaterialWindowPanel.init(this, this.controller);
        this.craftQuantityWindowPanel.init(this, this.controller);
        this.funnelBufferPanel.init(this, this.controller);
        // Quick Build 初始化会生成一次正式状态快照，其中的成本与尺寸文本可能读取鼠标射线。
        // 因此光标拾取器必须先完成绑定，不能等到所有面板初始化结束后再挂载。
        this.cursorPicker.init(this, this.controller, this.shapeController);
        this.quickBuildPanel.init(this, this.controller);
        this.cullingPanel.init(this, this.controller);
        this.workflowPanel.init(this, this.controller);
        this.resumePlacementPanel.init(this, this.controller);
        this.blueprintResumePanel.init(this, this.controller);
        this.linkedStoragePanel.init(this, this.controller);
        this.topBarPanel.init(this, this.controller);
        this.bottomPanel.init(this, this.controller);
        this.unifiedDock.init(this, this.controller);
        this.cameraInput.init(this, this.controller);
        RtsCullingClientState.syncForCurrentWorld();
        RtsCullingClientState.setActiveManager(this.cullingManager);
    }

public int centerLeftX() {
        return this.guiLeft;
    }

public int centerWidth() {
        return Math.max(200, this.xSize);
    }

public int centerRightX() {
        return this.guiLeft + centerWidth();
    }

public com.rtsforeman.legacy.ui.planner.UnifiedCommandDock getUnifiedDock() {
        return this.unifiedDock;
    }

public com.rtsforeman.legacy.ui.screen.Builder3DHud getBuilder3dHud() {
        return this.builder3dHud;
    }

public boolean isBlueprintTabActive() {
        return this.unifiedDock.isBlueprintTabActive();
    }

    // 蓝图库可以记住上次选择。只有切到蓝图放置工具时，预览和输入才使用这份选择。
    boolean isBlueprintPlacementToolActive() {
        return this.builder3dHud.getActiveTool() == com.rtsforeman.legacy.ui.screen.Builder3DHud.Tool.BLUEPRINT
                && !this.builder3dHud.isBlueprintCaptureBoxMode();
    }

    boolean isBlueprintSearchFocused() {
        return isBlueprintPlacementToolActive() && this.unifiedDock.isSearchFocused();
    }

public boolean isRadialWheelOpen() {
        return this.placementStateWheel.isOpen() || this.modeWheel.isOpen();
    }

public void openModeWheelForPreview() {
        int cx = Math.max(120, this.centerLeftX() + this.centerWidth() / 2);
        int cy = Math.max(96, this.height / 2 - 14);
        this.modeWheel.open(cx, cy, Math.max(1, this.width), Math.max(1, this.height));
    }

public void onQueueMutatedFromNei() {
        this.unifiedDock.onQueueMutatedFromNei();
        this.builder3dHud.showToast(RtsI18n.zhEn("已加入生产队列", "Added to production queue"));
    }

public void onStorageSyncArrived() {
        this.unifiedDock.onStorageSyncArrived();
    }

public boolean openProjectionFacingWheel(double mouseX, double mouseY,
                                         com.rtsforeman.legacy.building.projection.GhostProjection target) {
        return this.pointerGestureOwner.openProjectionFacingWheel(mouseX, mouseY, target);
    }

private int lastNeiLayoutHash = Integer.MIN_VALUE;

private static int computeNeiSideMargin(int screenWidth) {
        if (!com.rtsforeman.legacy.RtsConfig.uiShowBuilderNeiSidebars || !com.rtsforeman.legacy.compat.nei.NeiBridge.isNeiVisible()) {
            return 6;
        }
        return Math.max(114, Math.min(184, screenWidth / 5));
    }

private void syncCenterViewportBounds() {
        boolean neiActive = com.rtsforeman.legacy.RtsConfig.uiShowBuilderNeiSidebars && com.rtsforeman.legacy.compat.nei.NeiBridge.isNeiVisible();
        if (this.mc != null && this.width > 0 && this.height > 0) {
            com.rtsforeman.legacy.ui.glass.UiScaleFrame.update(this.mc);
            int vw = com.rtsforeman.legacy.ui.glass.UiScaleFrame.widthInt();
            int vh = com.rtsforeman.legacy.ui.glass.UiScaleFrame.heightInt();
            com.rtsforeman.legacy.ui.screen.CommanderLayout.ShellBounds bounds =
                    com.rtsforeman.legacy.ui.screen.CommanderLayout.computeBuilderViewport(
                            vw, vh, this.width, this.height, neiActive, com.rtsforeman.legacy.RtsConfig.uiCommanderWidthPercent);
            this.guiLeft = bounds.guiLeft();
            this.guiTop = bounds.guiTop();
            this.xSize = bounds.xSize();
            this.ySize = bounds.ySize();
        } else {
            int side = computeNeiSideMargin(this.width);
            int centerW = Math.max(220, this.width - side * 2);
            if (side * 2 + centerW > this.width) {
                side = Math.max(4, (this.width - centerW) / 2);
            }
            int topReserve = neiActive ? com.rtsforeman.legacy.ui.screen.CommanderLayout.NEI_TOP_CLEARANCE_MC : 4;
            int bottomReserve = neiActive
                    ? Math.max(com.rtsforeman.legacy.ui.planner.UnifiedCommandDock.NEI_SEARCH_BAR_CLEARANCE,
                            com.rtsforeman.legacy.ui.screen.CommanderLayout.NEI_BOTTOM_CLEARANCE_MC) : 4;
            this.guiLeft = (this.width - centerW) / 2;
            this.xSize = centerW;
            this.guiTop = topReserve;
            this.ySize = Math.max(120, this.height - topReserve - bottomReserve);
        }
        int layoutHash = ((this.guiLeft * 31 + this.guiTop) * 31 + this.xSize) * 31 + this.ySize * 7 + (neiActive ? 1 : 0);
        if (layoutHash != lastNeiLayoutHash) {
            lastNeiLayoutHash = layoutHash;
            com.rtsforeman.legacy.compat.nei.NeiBridge.refreshLayout(this);
        }
        this.unifiedDock.updateGeometry();
    }

public int[] getCenterViewportBoundsMc() {
        return new int[] { this.guiLeft, this.guiTop, this.xSize, this.ySize };
    }

public FontRenderer font() {
        return this.fontRendererObj;
    }

public int topBarBottomY() {
        return TOP_H;
    }

public boolean isStorageViewVisible() {
        return this.bottomPanel.isStorageBrowserVisible() || this.linkedStoragePanel.isOpen();
    }

public void triggerDamageFlash() {
        this.overlayRenderer.triggerDamageFlash();
    }

public void setHoveredFunnelBufferEntry(int index) {
        this.funnelBufferPanel.setHoveredEntry(index);
    }

public void toggleContainerOverlayEnabled() { this.uiStateManager.toggleContainerOverlayEnabled(); }

public void toggleOverlayShiftImportEnabled() { this.uiStateManager.toggleOverlayShiftImportEnabled(); }

public void toggleShowStorageReadyPopup() {
        this.uiStateManager.toggleShowStorageReadyPopup();
        if (!this.uiStateManager.isShowStorageReadyPopupEnabled()) {
            this.controller.clearStorageScanPopupState();
        }
    }

public void toggleShowWorkflowPanelEnabled() { this.uiStateManager.toggleShowWorkflowPanelEnabled(); }

public void toggleJadePanelTrackMouse() { this.uiStateManager.toggleJadePanelTrackMouse(); }

public void toggleJadePanelHidden() { this.uiStateManager.toggleJadePanelHidden(); }

public void toggleStorageRefreshQuietEnabled() { this.uiStateManager.toggleStorageRefreshQuietEnabled(); }

public void toggleStorageAutoRefreshEnabled() { this.uiStateManager.toggleStorageAutoRefreshEnabled(); }

public ShapeFillMode getShapeFillMode() {
        return this.shapeController.getShapeFillMode();
    }

public void setShapeFillMode(ShapeFillMode mode) {
        this.shapeController.setShapeFillMode(mode);
    }

public int getShapeRotateDegrees() {
        return this.shapeController.getShapeRotateDegrees();
    }

public void clearShapeBuildSession() {
        this.shapeController.clearShapeBuildSession();
    }

public boolean hasActiveShapeSession() {
        return this.shapeController.getShapeBuildSession() != null;
    }

public boolean isAwaitingBatchPlaceConfirm() {
        return this.shapeController.isAwaitingBatchPlaceConfirm();
    }

public boolean confirmPendingShapeBuild() {
        return this.shapeController.tryConfirmPendingShapeBuild(isShiftKeyDown());
    }

public void cancelShapeBuildSession() {
        this.shapeController.clearShapeBuildSession();
    }

public void rotateShapeByStep(int step) {
        this.shapeController.rotateShapeByStep(step);
    }

public ShapeDataRecords.GhostPreview getShapeGhostPreview() {
        return this.shapeController.getShapeGhostPreview();
    }

public List<ShapeDataRecords.GhostPreview> getConfirmedRangeDestroyPreviews() {
        return this.shapeController.getConfirmedRangeDestroyPreviews();
    }

public void ensureFillModeForShape(BuildShape shape) {
        this.shapeController.ensureFillModeForShape(shape);
    }

public boolean isQuickBuildOpen() {
        return canUseQuickBuild() && this.quickBuildPanel.isOpen();
    }

public void setQuickBuildOpen(boolean open) {
        if (open && !canUseQuickBuild()) {
            showQuickBuildLockedMessage();
            this.quickBuildPanel.setOpen(false);
            return;
        }
        this.quickBuildPanel.setOpen(open);
    }

public boolean canUseQuickBuild() {
        // 重构 A5：纯客户端投影快速建造形状与区域幽灵移除始终保持解锁可用！
        return true;
    }

public void showQuickBuildLockedMessage() {
        com.rtsforeman.legacy.building.projection.ProjectionManager.postHudToast(
                new ChatComponentTranslation("message.rtsbuilding.quick_build.remote_place_locked").getUnformattedText());
    }

    public void syncQuickBuildActiveState() { this.lifecycleOwner.syncQuickBuildActiveState(); }
public net.minecraft.client.Minecraft getMinecraft() {
        return this.mc;
    }

public RtsResumePlacementPanel getResumePlacementPanel() {
        return this.resumePlacementPanel;
    }

public RtsBlueprintResumePanel getBlueprintResumePanel() {
        return this.blueprintResumePanel;
    }

public double getCurrentMouseX() {
        return this.lastMouseX;
    }

public double getCurrentMouseY() {
        return this.lastMouseY;
    }

public GuiTextField getSearchBox() {
        return this.searchBox;
    }

public GuiTextField getCraftSearchBox() {
        return this.craftSearchBox;
    }

    @Override
    public void initGui() {
        syncCenterViewportBounds();
        super.initGui();
        // 恢复左侧 NEI 书签栏与右侧 NEI 物品网格之间精确的中央视口区域
        syncCenterViewportBounds();
        this.lifecycleOwner.init();
    }
    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
    @Override
    public void onGuiClosed() {
        // 1.12 的 onGuiClosed 同时覆盖“玩家主动关闭”和“被容器 GUI 替换”。
        // 主线只在主动 onClose 时退出 RTS；远程箱子覆盖屏幕时只能执行 removed 清理，
        // 否则随后按 Esc 关闭箱子就已经收到了错误的相机关闭状态。
        this.lifecycleOwner.removed();
        super.onGuiClosed();
        // 关闭 3D 建造界面时，若玩家仍挂载着虚拟 RtsDummyContainer（未被真实远程箱子容器替换），安全恢复为原版 inventoryContainer
        com.rtsforeman.legacy.production.execution.HeadlessContainerHelper.restorePlayerContainerOnRtsScreenClosed(this.mc, this.inventorySlots);
    }
    @Override
    public void updateScreen() { super.updateScreen(); this.lifecycleOwner.tick(); }
    /*
      处理带 RTS GUI 缩放重映射的鼠标点击输入。按优先级将点击依次路由至：
      模态弹窗、蓝图框选、基地点选择、浮动窗口层、区域挖掘、左键面板及世界点击动作。

      @return 点击被当前屏幕消费时返回 true，否则返回 false
     */
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        try (RtsGuiScaleCoordinator.InputFrame frame =
                     this.guiScaleCoordinator.beginInput()) {
            if (frame.requiresRemap()) {
                return mouseClicked(mouseX / frame.scale(), mouseY / frame.scale(), button);
            }
        }
        return this.pointerClickRouter.mouseClicked(mouseX, mouseY, button);
    }
    @Override
    protected void mouseClicked(int mouseX, int mouseY, int button) {
        // 当蓝图命名模态窗口（BlueprintNameWindowPanel）打开时，优先于 Builder3DHud 接收点击，防止侧边抽屉吞掉确认/取消按钮！
        if (!this.blueprintNameWindowPanel.isOpen() && this.builder3dHud.mouseClicked(mouseX, mouseY, button)) {
            return;
        }
        // 将中央 3D 世界视口以外的点击（左侧 NEI 书签栏、右侧 NEI 物品网格、底部 NEI 搜索框）
        // 直接转发给 GuiContainer.mouseClicked，确保 NEI 的 GuiContainerManager 钩子正常接收槽位点击与搜索框焦点！
        if (!this.blueprintNameWindowPanel.isOpen()
                && !this.isRadialWheelOpen()
                && !this.isMouseOverFloatingWindow(mouseX, mouseY)
                && !isWorldArea(mouseX, mouseY)) {
            blurSearchFocus();
            super.mouseClicked(mouseX, mouseY, button);
            return;
        }
        this.legacyDragButton = button;
        this.legacyDragLastX = mouseX;
        this.legacyDragLastY = mouseY;
        mouseClicked((double) mouseX, (double) mouseY, button);
    }

    void selectPlacementStateFromWheel( PlacementStateWheel.PlacementChoice choice, int button) { this.pointerActionOwner.selectPlacementStateFromWheel(choice, button); }
    void closePlacementStateWheelFromPointer(int button) { this.pointerActionOwner.closePlacementStateWheelFromPointer(button); }
    void selectModeFromWheelPointer(BuilderMode selectedMode, int button) { this.pointerActionOwner.selectModeFromWheelPointer(selectedMode, button); }
    void closeModeWheelFromPointer(int button) { this.pointerActionOwner.closeModeWheelFromPointer(button); }
boolean forwardUnhandledMouseClicked(double mouseX, double mouseY, int button) {
        return false;
    }

    boolean handleBlueprintCaptureClicks(double mouseX, double mouseY, int button) { return this.pointerActionOwner.handleBlueprintCaptureClicks(mouseX, mouseY, button); }
    boolean handleHomeSelectionClicks(double mouseX, double mouseY, int button) { return this.pointerActionOwner.handleHomeSelectionClicks(mouseX, mouseY, button); }
    boolean handleOverlayClicks(double mouseX, double mouseY, int button) { return this.pointerActionOwner.handleOverlayClicks(mouseX, mouseY, button); }
    boolean handleAreaMineClickBlock(double mouseX, double mouseY, int button) { return this.pointerActionOwner.handleAreaMineClickBlock(mouseX, mouseY, button); }
    boolean handleLeftClickInteractions(double mouseX, double mouseY, int button) { return this.pointerActionOwner.handleLeftClickInteractions(mouseX, mouseY, button); }
    boolean handleWorldClickActions(double mouseX, double mouseY, int button) { return this.pointerActionOwner.handleWorldClickActions(mouseX, mouseY, button); }
    boolean handleAdvancedShapeHandleClick(double mouseX, double mouseY, int button) { return this.pointerActionOwner.handleAdvancedShapeHandleClick(mouseX, mouseY, button); }
    boolean handleBatchConfirmMouse(double mouseX, double mouseY, int button) { return this.pointerActionOwner.handleBatchConfirmMouse(mouseX, mouseY, button); }
    public boolean mouseReleased(double mouseX, double mouseY, int button) { return this.pointerGestureOwner.mouseReleased(mouseX, mouseY, button); }
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) { return this.pointerGestureOwner.mouseDragged(mouseX, mouseY, button, dragX, dragY); }
    public void mouseMoved(double mouseX, double mouseY) { this.pointerGestureOwner.mouseMoved(mouseX, mouseY); }
    @Override
    protected void mouseMovedOrUp(int mouseX, int mouseY, int button) {
        if (button >= 0) {
            if (this.builder3dHud.mouseReleased(mouseX, mouseY, button)) return;
        }
        mouseReleased((double) mouseX, (double) mouseY, button);
        if (button == this.legacyDragButton) {
            this.legacyDragButton = -1;
            this.legacyDragLastX = Double.NaN;
            this.legacyDragLastY = Double.NaN;
        }
        // 转发给 GuiContainer.mouseMovedOrUp，使 NEI 的 overrideMouseUp -> NeiBridge.onMouseUp 正常触发！
        // 修复 Bug #17：当无头后台合成持有光标物品栈时，防止误触发 -999 槽位丢弃物品。
        boolean headlessCursorBusy = com.rtsforeman.legacy.production.execution.HeadlessContainerHelper.isServerContainerOpen(this.mc)
                && this.mc != null && this.mc.thePlayer != null
                && this.mc.thePlayer.inventory.getItemStack() != null;
        if (!this.blueprintNameWindowPanel.isOpen() && !headlessCursorBusy) {
            super.mouseMovedOrUp(mouseX, mouseY, button);
        }
    }
    @Override
    protected void mouseClickMove(int mouseX, int mouseY, int button, long timeSinceLastClick) {
        if (!this.blueprintNameWindowPanel.isOpen() && this.builder3dHud.mouseDragged(mouseX, mouseY)) {
            return;
        }
        if (!this.blueprintNameWindowPanel.isOpen()
                && !this.isRadialWheelOpen()
                && !this.isMouseOverFloatingWindow(mouseX, mouseY)
                && !isWorldArea(mouseX, mouseY)) {
            super.mouseClickMove(mouseX, mouseY, button, timeSinceLastClick);
            return;
        }
        double dragX = button == this.legacyDragButton && Double.isFinite(this.legacyDragLastX)
                ? mouseX - this.legacyDragLastX : 0.0D;
        double dragY = button == this.legacyDragButton && Double.isFinite(this.legacyDragLastY)
                ? mouseY - this.legacyDragLastY : 0.0D;
        this.legacyDragButton = button;
        this.legacyDragLastX = mouseX;
        this.legacyDragLastY = mouseY;
        mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }
    public boolean isCameraUpActionHeld() { return this.pointerGestureOwner.isCameraUpActionHeld(); }
    public boolean isCameraDownActionHeld() { return this.pointerGestureOwner.isCameraDownActionHeld(); }
    boolean runPrimaryActionAt(double mouseX, double mouseY) { return this.pointerGestureOwner.runPrimaryActionAt(mouseX, mouseY); }
    boolean runPrimaryActionAt(double mouseX, double mouseY, int mouseButton) { return this.pointerGestureOwner.runPrimaryActionAt(mouseX, mouseY, mouseButton); }
    boolean openPlacementStateWheel(double mouseX, double mouseY) { return this.pointerGestureOwner.openPlacementStateWheel(mouseX, mouseY); }
    void closePlacementStateWheel() { this.pointerGestureOwner.closePlacementStateWheel(); }
    void closePlacementStateWheelImmediately() { this.pointerGestureOwner.closePlacementStateWheelImmediately(); }
    void releasePlacementWheelPointer() { this.pointerGestureOwner.releasePlacementWheelPointer(); }
    boolean tryUseMainHandItemInAir() { return this.worldQueryOwner.tryUseMainHandItemInAir(); }
    boolean canUseMainHandItemInAir() { return this.pointerGestureOwner.canUseMainHandItemInAir(); }
    /**
     * 处理带 RTS GUI 缩放重映射的鼠标滚轮事件。按优先级将滚轮输入路由至
     * 已打开弹窗、设置菜单、轮盘面板、指南面板、底部面板、形状高度预览、旋转模式与物品栏切换。
     */
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        try (RtsGuiScaleCoordinator.InputFrame frame =
                     this.guiScaleCoordinator.beginInput()) {
            if (frame.requiresRemap()) {
                return mouseScrolled(mouseX / frame.scale(), mouseY / frame.scale(), scrollX, scrollY);
            }
        }
        return this.scrollRouter.mouseScrolled(
                mouseX, mouseY, scrollX, scrollY);
    }
    public boolean canCtrlRotateCamera() {
        return !isSearchFocused()
                && !this.placementStateWheel.isOpen()
                && !this.modeWheel.isOpen()
                && !this.controller.isHomeSelectionMode();
    }

    @Override
    public void handleMouseInput() {
        if (this.controller != null && this.controller.isRotateCaptured()) {
            // 按住 Ctrl 旋转镜头期间，由原始 Mouse.getDX()/getDY() 按完整渲染帧率驱动旋转；
            // 此时仍允许鼠标滚轮缩放，但忽略指针锁定期间杂散的点击与移动事件。
            int wheel = Mouse.getEventDWheel();
            if (wheel != 0) {
                this.controller.queueScroll(com.rtsforeman.legacy.building.projection.AreaBoxSelection.normalizeWheelScrollNotches(wheel));
            }
            return;
        }
        super.handleMouseInput();
        int wheel = Mouse.getEventDWheel();
        if (wheel != 0) {
            int x = Mouse.getEventX() * this.width / Math.max(1, this.mc.displayWidth);
            int y = this.height - Mouse.getEventY() * this.height / Math.max(1, this.mc.displayHeight) - 1;
            mouseScrolled(x, y, 0.0D, com.rtsforeman.legacy.building.projection.AreaBoxSelection.normalizeWheelScrollNotches(wheel));
        }
    }

    /**
     * 处理键盘按键按下事件。按优先级依次分发至弹窗、蓝图面板、覆盖层、
     * 世界交互、搜索框、工具栏槽位与灵敏度调节处理器。
     */
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return this.keyPressRouter.keyPressed(keyCode, scanCode, modifiers);
    }
    @Override
    protected void keyTyped(char typedChar, int keyCode) {
        // 当任意 NEI 文本输入框（搜索框或数量框）持有焦点时，按 Esc 仅取消输入框焦点，而不关闭 BuilderScreen！
        if (com.rtsforeman.legacy.compat.nei.NeiBridge.isAnyTextFieldFocused()) {
            if (keyCode == Keyboard.KEY_ESCAPE) {
                com.rtsforeman.legacy.compat.nei.NeiBridge.clearNeiTextFocus();
                return;
            }
            super.keyTyped(typedChar, keyCode);
            return;
        }
        if (!this.blueprintNameWindowPanel.isOpen() && this.builder3dHud.keyTyped(typedChar, keyCode)) {
            return;
        }
        // 在 3D 建造器内按 [P] / [Shift+P] 可暂停/恢复或紧急停止自动化任务！
        int stopKey = com.rtsforeman.legacy.client.RtsKeyHandler.KEY_STOP_ALL.getKeyCode();
        if (!isSearchFocused() && stopKey != Keyboard.KEY_NONE && keyCode == stopKey) {
            if (net.minecraft.client.gui.GuiScreen.isShiftKeyDown()) {
                com.rtsforeman.legacy.production.execution.TaskManager.get().stopAll(true);
                com.rtsforeman.legacy.ui.island.MuoniumIslandBridge.publishNotice(
                        RtsI18n.zhEn("一键急停", "Emergency Stop"),
                        RtsI18n.zhEn("全部自动化与建造已强制停止", "All automation and building stopped"),
                        "err");
                this.builder3dHud.showToast(RtsI18n.zhEn("已强制停止全部自动化任务", "Force-stopped all automation tasks"));
            } else {
                String msg = com.rtsforeman.legacy.production.execution.TaskManager.get().togglePauseOrStopFromHotkey();
                if (msg != null && !msg.isEmpty()) {
                    this.builder3dHud.showToast(msg);
                }
            }
            return;
        }
        // 在 3D 建造器内按 [B] 可干净返回 TRM-UI 指挥官控制台！
        int commanderKey = com.rtsforeman.legacy.client.RtsKeyHandler.getOpenRtsKeyCode();
        if (!isSearchFocused() && commanderKey != Keyboard.KEY_NONE && keyCode == commanderKey) {
            if (this.controller != null && this.controller.isEnabled()) {
                this.controller.setLocalCameraEnabled(false, false);
            }
            this.mc.displayGuiScreen(new com.rtsforeman.legacy.ui.screen.LiquidCommanderScreen());
            return;
        }
        boolean keyHandled = keyPressed(keyCode, 0, 0);
        int physKey = com.rtsforeman.legacy.ui.screen.ImeFocusBridge.normalizePhysicalKeyCode(keyCode);
        boolean customNonGtfIme = this.blueprintNameWindowPanel.isOpen()
                && com.rtsforeman.legacy.ui.screen.ImeFocusBridge.isLwjgl3ifyTextInputActive();
        boolean skipDupChar = com.rtsforeman.legacy.ui.screen.ImeFocusBridge.shouldSkipDuplicatePhysicalChar(
                typedChar, physKey, net.minecraft.client.gui.GuiScreen.isCtrlKeyDown(), customNonGtfIme);
        boolean charHandled = !skipDupChar && !Character.isISOControl(typedChar) && charTyped(typedChar, 0);
        if (charHandled && customNonGtfIme) {
            com.rtsforeman.legacy.ui.screen.ImeFocusBridge.clearLwjgl3ifyTextBuffer();
        }
        if (keyHandled || charHandled) return;
        if (keyCode == Keyboard.KEY_ESCAPE) {
            if (hasActiveShapeSession()) {
                cancelShapeBuildSession();
                this.builder3dHud.showToast(RtsI18n.zhEn("已取消当前区域选区", "Cancelled current area selection"));
                return;
            }
            this.lifecycleOwner.onClose();
        }
        super.keyTyped(typedChar, keyCode);
    }
    @Override
    public void handleKeyboardInput() {
        int rawKey = Keyboard.getEventKey();
        char rawChar = Keyboard.getEventCharacter();
        int keyCode = rawKey == Keyboard.KEY_NONE ? rawChar + 256 : rawKey;
        if (Keyboard.getEventKeyState()
                || (rawKey == Keyboard.KEY_NONE && Character.isDefined(rawChar) && rawChar != '\0')) {
            super.handleKeyboardInput();
        } else {
            keyReleased(keyCode, 0, 0);
        }
    }

    void closePlacementStateWheelFromKey() { this.keyboardActionOwner.closePlacementStateWheelFromKey(); }
boolean forwardUnhandledKeyPressed(int keyCode, int scanCode, int modifiers) {
        return false;
    }

    boolean handleBlueprintKeys(int keyCode, int scanCode, int modifiers) { return this.keyboardActionOwner.handleBlueprintKeys(keyCode, scanCode, modifiers); }
    boolean handleHomeSelectionKey(int keyCode) { return this.keyboardActionOwner.handleHomeSelectionKey(keyCode); }
    boolean handleOverlayKeys(int keyCode, int scanCode, int modifiers) { return this.keyboardActionOwner.handleOverlayKeys(keyCode, scanCode, modifiers); }
    boolean handleWorldInteractionKeys(int keyCode, int scanCode, int modifiers) { return this.keyboardActionOwner.handleWorldInteractionKeys(keyCode, scanCode, modifiers); }
    boolean handlePlacedBlockRotationKey(int keyCode) { return this.keyboardActionOwner.handlePlacedBlockRotationKey(keyCode); }
    boolean handleSelectionBoxKeys(int keyCode, int scanCode, int modifiers) { return this.keyboardActionOwner.handleSelectionBoxKeys(keyCode, scanCode, modifiers); }
    boolean handleBatchConfirmKey(int keyCode, int scanCode) { return this.keyboardActionOwner.handleBatchConfirmKey(keyCode, scanCode); }
    boolean handleSearchFocusKeys(int keyCode, int scanCode, int modifiers) { return this.keyboardActionOwner.handleSearchFocusKeys(keyCode, scanCode, modifiers); }
    boolean handleToolSlotKeys(int keyCode, int scanCode, int modifiers) { return this.keyboardActionOwner.handleToolSlotKeys(keyCode, scanCode, modifiers); }
    boolean handleSensitivityKeys(int keyCode, int scanCode) { return this.keyboardActionOwner.handleSensitivityKeys(keyCode, scanCode); }
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) { return this.keyboardSessionOwner.keyReleased(keyCode, scanCode, modifiers); }
    void handleRtsFlightToggle() { this.keyboardSessionOwner.handleRtsFlightToggle(); }
    boolean handleModeKeyPressed(int keyCode, int scanCode) { return this.keyboardSessionOwner.handleModeKeyPressed(keyCode, scanCode); }
    boolean switchToModeFromKey(BuilderMode mode, boolean funnelEnabled) { return this.keyboardSessionOwner.switchToModeFromKey(mode, funnelEnabled); }
    public boolean charTyped(char codePoint, int modifiers) { return this.keyboardSessionOwner.charTyped(codePoint, modifiers); }
    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTick) {
        syncCenterViewportBounds();
        // 委托给 GuiContainer.drawScreen，使 GTNH 2.9.0 的 NEI ASM 钩子能与中央 RTS UI 并排渲染
        // 左侧书签栏、右侧物品网格、底部搜索框以及 NEI 悬浮提示！
        super.drawScreen(mouseX, mouseY, partialTick);
    }

    @Override
    protected void drawGuiContainerBackgroundLayer(float partialTick, int mouseX, int mouseY) {
        this.renderOwner.render(new LegacyGuiGraphics(this.mc, this.width, this.height), mouseX, mouseY, partialTick);
    }

    @Override
    protected void drawGuiContainerForegroundLayer(int mouseX, int mouseY) {
        this.renderOwner.renderForegroundOverlays(
                new LegacyGuiGraphics(this.mc, this.width, this.height), mouseX, mouseY);
    }
    public void render(LegacyGuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) { this.renderOwner.render(guiGraphics, mouseX, mouseY, partialTick); }
    void resetHoverStates() { this.renderOwner.resetHoverStates(); }
    void renderHoveredItemTooltips(LegacyGuiGraphics g, int mouseX, int mouseY) { this.renderOwner.renderHoveredItemTooltips(g, mouseX, mouseY); }
    public void renderTopGuideHint(LegacyGuiGraphics g, List<TopBarTypes.TopBarButtonLayout> topButtons) { this.renderOwner.renderTopGuideHint(g, topButtons); }
    void drawGuiBindCursor(LegacyGuiGraphics g, int mouseX, int mouseY) { this.renderOwner.drawGuiBindCursor(g, mouseX, mouseY); }
static boolean hasRecipeViewerLoaded() {
        return Loader.isModLoaded("jei")
                || Loader.isModLoaded("emi")
                || Loader.isModLoaded("roughlyenoughitems");
    }

    public void persistUiState() { this.windowActionOwner.persistUiState(); }
    public void adjustRtsGuiScale(double delta) { this.windowActionOwner.adjustRtsGuiScale(delta); }
    public double getRtsGuiScale() { return this.windowActionOwner.getRtsGuiScale(); }
    public String rtsGuiScaleLabel() { return this.windowActionOwner.rtsGuiScaleLabel(); }
    public RtsFloatingWindowLayer getFloatingWindowLayer() { return this.windowActionOwner.getFloatingWindowLayer(); }
    public ClientRtsController uiController() { return this.windowActionOwner.uiController(); }
    public boolean isQuickBuildRangeDestroyMode() { return this.windowActionOwner.isQuickBuildRangeDestroyMode(); }
    public boolean isQuickBuildRangeDestroyChainMode() { return this.windowActionOwner.isQuickBuildRangeDestroyChainMode(); }
    public boolean isQuickBuildCreativeOverwriteEnabled() { return this.windowActionOwner.isQuickBuildCreativeOverwriteEnabled(); }
    public boolean isAdvancedRangeDestroyBoxMode() { return this.windowActionOwner.isAdvancedRangeDestroyBoxMode(); }
    public boolean isAdvancedRangeDestroyShapeMode() { return this.windowActionOwner.isAdvancedRangeDestroyShapeMode(); }
    public boolean isAdvancedShapeMode() { return this.windowActionOwner.isAdvancedShapeMode(); }
    public boolean isRoundShapeVertical(BuildShape shape) { return this.windowActionOwner.isRoundShapeVertical(shape); }
    public String activeQuickBuildShapeLabel() { return this.windowActionOwner.activeQuickBuildShapeLabel(); }
    public boolean handleQuickBuildRangeDestroyClick(double mouseX, double mouseY) { return this.windowActionOwner.handleQuickBuildRangeDestroyClick(mouseX, mouseY); }
    public void setQuickBuildMode(QuickBuildMode mode) { this.windowActionOwner.setQuickBuildMode(mode); }
    public int getUltimineLimit() { return this.windowActionOwner.getUltimineLimit(); }
    public boolean isAreaMineHeightPreview() { return this.windowActionOwner.isAreaMineHeightPreview(); }
    public int getShapeUndoSize() { return this.windowActionOwner.getShapeUndoSize(); }
    public int getPendingGuiBindSlot() { return this.windowActionOwner.getPendingGuiBindSlot(); }
    public void setPendingGuiBindSlot(int slot) { this.windowActionOwner.setPendingGuiBindSlot(slot); }
    public void clearPendingGuiBind() { this.windowActionOwner.clearPendingGuiBind(); }
    public void toggleQuickBuild() { this.windowActionOwner.toggleQuickBuild(); }
    public void openCraftQuantityWindow(CraftableEntry entry) { this.windowActionOwner.openCraftQuantityWindow(entry); }
    public void submitCraftQuantityWindowIfReady() { this.windowActionOwner.submitCraftQuantityWindowIfReady(); }
    boolean handleFloatingWindowClick(double mouseX, double mouseY, int button) { return this.windowActionOwner.handleFloatingWindowClick(mouseX, mouseY, button); }
    boolean handleFloatingWindowDrag(double mouseX, double mouseY, int button, double dragX, double dragY) { return this.windowActionOwner.handleFloatingWindowDrag(mouseX, mouseY, button, dragX, dragY); }
    boolean handleFloatingWindowRelease(double mouseX, double mouseY, int button) { return this.windowActionOwner.handleFloatingWindowRelease(mouseX, mouseY, button); }
    public boolean isMouseOverFloatingWindow(double mouseX, double mouseY) { return this.windowActionOwner.isMouseOverFloatingWindow(mouseX, mouseY); }
    public void closeGearMenu() { this.windowActionOwner.closeGearMenu(); }
    public void toggleGearMenu() { this.windowActionOwner.toggleGearMenu(); }
    public void toggleTopGuide(int x, int y) { this.windowActionOwner.toggleTopGuide(x, y); }
    public void openAiChat() { this.windowActionOwner.openAiChat(); }
    public boolean canUseRangeCulling() { return this.modeSessionOwner.canUseRangeCulling(); }
    public boolean isRangeCullingManagementActive() { return this.modeSessionOwner.isRangeCullingManagementActive(); }
    public void toggleRangeCullingManagement() { this.modeSessionOwner.toggleRangeCullingManagement(); }

    /** 添加一个 3D 客户端视觉剔除盒，并立即触发 Angelica/Forge 区块网格重建。 */
    public boolean addCullingBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        RtsCullingClientState.syncForCurrentWorld();
        RtsCullingClientState.setActiveManager(this.cullingManager);
        return this.cullingManager.addBoxDirect(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** 返回当前所有活跃的 3D 剔除盒（修复 Bug #16：支持按区域单独恢复）。 */
    public java.util.List<com.rtsforeman.legacy.building.topdown.client.screen.culling.RtsCullingBox> getCullingBoxes() {
        return new java.util.ArrayList<>(this.cullingManager.boxes());
    }

    /** 按 ID 移除单个剔除盒，并仅重建其受影响的区块（修复 Bug #16）。 */
    public boolean removeCullingBox(int boxId) {
        boolean removed = this.cullingManager.removeBoxById(boxId);
        com.rtsforeman.legacy.building.topdown.client.screen.culling.RtsCullingManager activeMgr =
                RtsCullingClientState.activeManager();
        if (!removed && activeMgr != null && activeMgr != this.cullingManager) {
            removed = activeMgr.removeBoxById(boxId);
        }
        return removed;
    }

    /** 重新显式显示光标下方任意剔除盒内的单个隐藏方块（修复 Bug #16）。 */
    public BlockPos revealCulledBlockAtCursor() {
        RayTraceResult hit = this.cursorPicker.pickBlockHitIgnoringRangeCulling(false);
        if (hit == null || hit.getBlockPos() == null) return null;
        BlockPos pos = hit.getBlockPos();
        if (!this.cullingManager.shouldCullWorldBlock(pos.getX(), pos.getY(), pos.getZ())) return null;
        this.cullingManager.revealWorldBlock(pos);
        com.rtsforeman.legacy.building.topdown.client.screen.culling.RtsCullingManager activeMgr =
                RtsCullingClientState.activeManager();
        if (activeMgr != null && activeMgr != this.cullingManager) {
            activeMgr.revealWorldBlock(pos);
        }
        return pos;
    }

    /** 拾取当前 3D 光标射线命中的最近隐藏剔除盒（修复 Bug #16）。 */
    public com.rtsforeman.legacy.building.topdown.client.screen.culling.RtsCullingBox pickCullingBoxAtCursor() {
        if (this.mc == null || this.mc.renderViewEntity == null) return null;
        com.rtsforeman.legacy.building.topdown.platform.math.Vec3d origin = this.cursorPicker.currentRayOrigin();
        com.rtsforeman.legacy.building.topdown.platform.math.Vec3d dir = this.cursorPicker.computeCursorRayDirection();
        if (origin == null || dir == null) return null;
        return this.cullingManager.pickBoxAtRay(origin, dir, 128.0D);
    }

    /** 返回当前世界/维度下活跃的 3D 剔除盒数量。 */
    public int getActiveCullingBoxCount() {
        return this.cullingManager.boxes().size();
    }

    /** 清空所有活跃的 3D 剔除盒并立即重建受影响区块，使全部隐藏方块恢复显示。 */
    public int clearAllCullingBoxes() {
        int cleared = this.cullingManager.clearAllAndRefresh();
        com.rtsforeman.legacy.building.topdown.client.screen.culling.RtsCullingManager activeMgr =
                RtsCullingClientState.activeManager();
        if (activeMgr != null && activeMgr != this.cullingManager) {
            cleared += activeMgr.clearAllAndRefresh();
        }
        return cleared;
    }
    public void openBottomGuide(int x, int y) { this.modeSessionOwner.openBottomGuide(x, y); }
    public boolean isGuideOpen() { return this.modeSessionOwner.isGuideOpen(); }
    public boolean isGearMenuOpen() { return this.modeSessionOwner.isGearMenuOpen(); }
    public boolean isCraftQuantityDialogOpen() { return this.modeSessionOwner.isCraftQuantityDialogOpen(); }
    void activateFunnelHotkey() { this.modeSessionOwner.activateFunnelHotkey(); }
    void deactivateFunnelHotkey() { this.modeSessionOwner.deactivateFunnelHotkey(); }
    void beginFunnelMouseHold(int button) { this.modeSessionOwner.beginFunnelMouseHold(button); }
    void endFunnelMouseHold(int button) { this.modeSessionOwner.endFunnelMouseHold(button); }
    void syncFunnelHoldState() { this.modeSessionOwner.syncFunnelHoldState(); }
    void updateModeWheelAltState() { this.modeSessionOwner.updateModeWheelAltState(); }
    boolean canOpenModeWheel() { return this.modeSessionOwner.canOpenModeWheel(); }
    void selectModeFromWheel(BuilderMode mode) { this.modeSessionOwner.selectModeFromWheel(mode); }
    boolean handleRangeCullingSelectionClick(double mouseX, double mouseY, int button) { return this.worldQueryOwner.handleRangeCullingSelectionClick(mouseX, mouseY, button); }
    boolean handleRangeCullingWorldAction(double mouseX, double mouseY) { return this.worldQueryOwner.handleRangeCullingWorldAction(mouseX, mouseY); }
    boolean handleBoxHandleDrag(int button, double dragX, double dragY) { return this.modeSessionOwner.handleBoxHandleDrag(button, dragX, dragY); }
    double[] screenAxisForDirection(EnumFacing direction) { return this.modeSessionOwner.screenAxisForDirection(direction); }
    void updateRangeCullingHover(double mouseX, double mouseY) { this.modeSessionOwner.updateRangeCullingHover(mouseX, mouseY); }
    void updateAdvancedRangeDestroyHover(double mouseX, double mouseY) { this.modeSessionOwner.updateAdvancedRangeDestroyHover(mouseX, mouseY); }
    public boolean isBlueprintPlacementModeLocked() { return this.modeSessionOwner.isBlueprintPlacementModeLocked(); }
    void enforceBlueprintPlacementModeLock() { this.modeSessionOwner.enforceBlueprintPlacementModeLock(); }
    void quickDropSelectedAtCursor() { this.modeSessionOwner.quickDropSelectedAtCursor(); }
    public void blurSearchFocus() { this.worldQueryOwner.blurSearchFocus(); }
    public void focusStorageSearchBox() { this.worldQueryOwner.focusStorageSearchBox(); }
    public void focusCraftSearchBox() { this.worldQueryOwner.focusCraftSearchBox(); }
    public boolean isWorldArea(double mouseX, double mouseY) {
        return this.worldQueryOwner.isWorldArea(mouseX, mouseY);
    }
    public int getBottomY() { return this.worldQueryOwner.getBottomY(); }
    public int getFloatingPanelAvailableHeight(int panelY) { return this.worldQueryOwner.getFloatingPanelAvailableHeight(panelY); }
    boolean isInsideBottomPanel(double mouseX, double mouseY) { return this.worldQueryOwner.isInsideBottomPanel(mouseX, mouseY); }
    public boolean isSearchFocused() { return this.worldQueryOwner.isSearchFocused(); }
    public int getSelectedToolSlot() { return this.worldQueryOwner.getSelectedToolSlot(); }
    ItemStack getSelectedToolStack() { return this.worldQueryOwner.getSelectedToolStack(); }
    String resolveGuiBindingItemId(RayTraceResult hit) { return this.worldQueryOwner.resolveGuiBindingItemId(hit); }
    public boolean canUseToolSlotShapeSource() { return this.worldQueryOwner.canUseToolSlotShapeSource(); }
    boolean tryAssignQuickSlotFromToolSelection(int pinIndex) { return this.worldQueryOwner.tryAssignQuickSlotFromToolSelection(pinIndex); }
    public void setSelectedToolSlot(int slot) { this.worldQueryOwner.setSelectedToolSlot(slot); }
    public BlueprintGhostPreview getBlueprintGhostPreview() { return this.previewQueryOwner.getBlueprintGhostPreview(); }
    public List<BlockPos> collectUltiminePreviewBlocks() { return this.previewQueryOwner.collectUltiminePreviewBlocks(); }
    List<BlockPos> filterToBounds(List<BlockPos> blocks) { return this.previewQueryOwner.filterToBounds(blocks); }
    boolean isMovePlayerActionMouse(int button) { return this.previewQueryOwner.isMovePlayerActionMouse(button); }
    boolean isMovePlayerActionKey(int keyCode, int scanCode) { return this.previewQueryOwner.isMovePlayerActionKey(keyCode, scanCode); }
    boolean handleMovePlayerActionAt(double mouseX, double mouseY) { return this.previewQueryOwner.handleMovePlayerActionAt(mouseX, mouseY); }
    public void enableRtsScissor(LegacyGuiGraphics g, int x1, int y1, int x2, int y2) { this.previewQueryOwner.enableRtsScissor(g, x1, y1, x2, y2); }
    public String trimToWidth(String text, int maxWidth) { return this.previewQueryOwner.trimToWidth(text, maxWidth); }
    public String text(String key, Object... args) { return this.previewQueryOwner.text(key, args); }
    public String selectedItemStatusLabel() { return this.previewQueryOwner.selectedItemStatusLabel(); }
    boolean hasMainHandItem() { return this.worldQueryOwner.hasMainHandItem(); }
    ItemStack resolveCursorPreview() { return this.previewQueryOwner.resolveCursorPreview(); }
    boolean shouldRenderFunnelCursor() { return this.previewQueryOwner.shouldRenderFunnelCursor(); }
    public Vec3d computeCursorRayDirection() { return this.previewQueryOwner.computeCursorRayDirection(); }
    public Vec3d currentRayOrigin() { return this.previewQueryOwner.currentRayOrigin(); }
    public EnumFacing currentCameraHorizontalDirection() { return this.previewQueryOwner.currentCameraHorizontalDirection(); }
    public PlacedBlockRotationHandles getRotationHandles() { return this.previewQueryOwner.getRotationHandles(); }
    public RayTraceResult pickBlockHit() { return this.previewQueryOwner.pickBlockHit(); }
    public InteractionTypes.InteractionTarget pickInteractionTarget(boolean includeFluidSource) { return this.previewQueryOwner.pickInteractionTarget(includeFluidSource); }
    public ScreenShapeController getShapeController() { return this.previewQueryOwner.getShapeController(); }
    public String fillModeLabel(ShapeFillMode mode) { return this.previewQueryOwner.fillModeLabel(mode); }
public static String shapeDimensionLabel(BuildShape shape) {
        return ScreenShapeController.shapeDimensionLabel(shape);
    }

    public String currentShapeSizeText() { return this.previewQueryOwner.currentShapeSizeText(); }
    public String currentShapeCostText() { return this.previewQueryOwner.currentShapeCostText(); }
    public String pendingShapeStatusText() { return this.previewQueryOwner.pendingShapeStatusText(); }
    public String shapeLabel(BuildShape shape) { return this.previewQueryOwner.shapeLabel(shape); }
    boolean isAltDown() { return this.previewQueryOwner.isAltDown(); }
    boolean isAltDownForInput() { return this.worldQueryOwner.isAltDownForInput(); }
    public double currentMouseX() { return this.previewQueryOwner.currentMouseX(); }
    public double currentMouseY() { return this.previewQueryOwner.currentMouseY(); }
    int uiWidth() { return this.width; }
    int uiHeight() { return this.height; }
    boolean forwardUnhandledMouseReleased(double x, double y, int button) { return false; }
    boolean forwardUnhandledMouseDragged(double x, double y, int button, double dx, double dy) { return false; }
    void forwardUnhandledMouseMoved(double x, double y) { }
    boolean forwardUnhandledKeyReleased(int key, int scan, int modifiers) { return false; }
    boolean forwardUnhandledCharTyped(char codePoint, int modifiers) { return false; }
}
