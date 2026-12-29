package com.rtsforeman.legacy.building.topdown.client.screen.standalone;


import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.client.screen.blueprint.*;
import com.rtsforeman.legacy.building.topdown.client.screen.craft.RtsCraftQuantityWindowPanel;
import com.rtsforeman.legacy.building.topdown.client.screen.culling.RtsCullingClientState;
import com.rtsforeman.legacy.building.topdown.client.screen.culling.RtsCullingManager;
import com.rtsforeman.legacy.building.topdown.client.screen.culling.RtsCullingPanel;
import com.rtsforeman.legacy.building.topdown.client.screen.funnel.FunnelBufferPanel;
import com.rtsforeman.legacy.building.topdown.client.screen.gear.GearMenuPanel;
import com.rtsforeman.legacy.building.topdown.client.screen.guide.GuidePanel;
import com.rtsforeman.legacy.building.topdown.client.screen.guide.RtsAiChatPanel;
import com.rtsforeman.legacy.building.topdown.client.screen.handler.ScreenCursorPicker;
import com.rtsforeman.legacy.building.topdown.client.screen.handler.ScreenShapeController;
import com.rtsforeman.legacy.building.topdown.client.screen.handler.StorageLinkDetailHandler;
import com.rtsforeman.legacy.building.topdown.client.screen.input.CameraInputHandler;
import com.rtsforeman.legacy.building.topdown.client.screen.mode.BuilderModeWheel;
import com.rtsforeman.legacy.building.topdown.client.screen.mode.PlacedBlockRotationHandles;
import com.rtsforeman.legacy.building.topdown.client.screen.mode.PlacementStateWheel;
import com.rtsforeman.legacy.building.topdown.client.screen.overlay.LeftDockedTooltipRenderer;
import com.rtsforeman.legacy.building.topdown.client.screen.overlay.PlayerStatusRenderer;
import com.rtsforeman.legacy.building.topdown.client.screen.overlay.RtsScreenOverlayRenderer;
import com.rtsforeman.legacy.building.topdown.client.screen.panel.BottomPanel;
import com.rtsforeman.legacy.building.topdown.client.screen.panel.RtsFloatingWindowLayer;
import com.rtsforeman.legacy.building.topdown.client.screen.quickbuild.QuickBuildPanel;
import com.rtsforeman.legacy.building.topdown.client.screen.storage.LinkedStoragePanel;
import com.rtsforeman.legacy.building.topdown.client.screen.topbar.TopBarPanel;
import com.rtsforeman.legacy.building.topdown.client.screen.workflow.RtsBlueprintResumePanel;
import com.rtsforeman.legacy.building.topdown.client.screen.workflow.RtsResumePlacementPanel;
import com.rtsforeman.legacy.building.topdown.client.screen.workflow.RtsWorkflowPanel;
import com.rtsforeman.legacy.building.topdown.client.state.RtsScreenUiStateManager;
import com.rtsforeman.legacy.building.topdown.common.build.BuilderMode;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.inventory.Slot;
import net.minecraft.util.IChatComponent;


import static com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreenConstants.*;

/** BuilderScreen 的组件与交互会话状态；继承 GuiContainer 以原生承载 GTNH 2.9.0 NEI（左书签 + 右物品搜索）。 */
abstract class BuilderScreenComponentState extends GuiContainer {
    ClientRtsController controller;
    final com.rtsforeman.legacy.ui.planner.UnifiedCommandDock unifiedDock = new com.rtsforeman.legacy.ui.planner.UnifiedCommandDock();
    final com.rtsforeman.legacy.ui.screen.Builder3DHud builder3dHud = new com.rtsforeman.legacy.ui.screen.Builder3DHud();
    GuiTextField searchBox;
    GuiTextField craftSearchBox;
    final FunnelBufferPanel funnelBufferPanel = new FunnelBufferPanel();
    final QuickBuildPanel quickBuildPanel = new QuickBuildPanel();
    final LinkedStoragePanel linkedStoragePanel = new LinkedStoragePanel();
    final BlueprintWindowPanel blueprintWindowPanel = new BlueprintWindowPanel();
    final RtsCraftQuantityWindowPanel craftQuantityWindowPanel = new RtsCraftQuantityWindowPanel();
    final BlueprintNameWindowPanel blueprintNameWindowPanel = new BlueprintNameWindowPanel();
    final BlueprintMaterialWindowPanel blueprintMaterialWindowPanel = new BlueprintMaterialWindowPanel();
    final RtsCullingManager cullingManager = RtsCullingClientState.persistentManager();
    final RtsCullingPanel cullingPanel = new RtsCullingPanel(this.cullingManager);
    final TopBarPanel topBarPanel = new TopBarPanel();
    final BottomPanel bottomPanel = new BottomPanel();
    LeftDockedTooltipRenderer leftDockedTooltipRenderer;
    final ScreenShapeController shapeController = new ScreenShapeController();
    final ScreenCursorPicker cursorPicker = new ScreenCursorPicker();
    final CameraInputHandler cameraInput = new CameraInputHandler();
    final BuilderModeWheel modeWheel = new BuilderModeWheel();
    final PlacedBlockRotationHandles rotationHandles = new PlacedBlockRotationHandles();
    final PlacementStateWheel placementStateWheel = new PlacementStateWheel();
    final GuidePanel guidePanel = new GuidePanel();
    final RtsAiChatPanel aiChatPanel = new RtsAiChatPanel();
    final GearMenuPanel gearMenuPanel = new GearMenuPanel();
    RtsScreenUiStateManager uiStateManager;
    RtsGuiScaleCoordinator guiScaleCoordinator;
    BuilderScreenPointerClickRouter pointerClickRouter;
    BuilderScreenPrimaryActionRouter primaryActionRouter;
    BuilderScreenScrollRouter scrollRouter;
    BuilderScreenKeyPressRouter keyPressRouter;
    RtsScreenOverlayRenderer overlayRenderer;
    PlayerStatusRenderer playerStatusRenderer;
    RtsFloatingWindowLayer floatingWindowLayer;
    StorageLinkDetailHandler storageLinkDetailHandler;
    final RtsWorkflowPanel workflowPanel = new RtsWorkflowPanel();
    final RtsResumePlacementPanel resumePlacementPanel = new RtsResumePlacementPanel();
    final RtsBlueprintResumePanel blueprintResumePanel = new RtsBlueprintResumePanel();
    boolean funnelHotkeyHeld = false;
    BuilderMode modeBeforeFunnelHotkey = BuilderMode.INTERACT;
    boolean funnelHotkeyTemporaryMode = false;
    int funnelMouseHoldButton = -1;
    boolean modeWheelAltWasDown = false;
    int modeWheelConsumedMouseButton = -1;
    int placementStateWheelConsumedMouseButton = -1;
    double placementWheelRestoreMouseX = Double.NaN;
    double placementWheelRestoreMouseY = Double.NaN;
    int lastMouseX = 0;
    int lastMouseY = 0;
    int legacyDragButton = -1;
    double legacyDragLastX = Double.NaN;
    double legacyDragLastY = Double.NaN;
    int pendingGuiBindSlot = -1;
    long lastCtrlRightClickTime = 0;
    static final long CTRL_DOUBLE_CLICK_THRESHOLD_MS = 300;
    int rtsFlightToggleCooldownTicks = 0;

    BuilderScreenComponentState(IChatComponent title) {
        super(new com.rtsforeman.legacy.ui.planner.RtsDummyContainer());
    }

    @Override
    public void drawDefaultBackground() {
        // 保持 3D RTS 世界画面完全通透（不绘制原版背包的深色半透明遮罩背景）。
    }

    @Override
    protected void handleMouseClick(Slot slotIn, int slotId, int clickedButton, int clickType) {
        // 纯客户端占位虚拟容器：严禁向服务端发送 C0EPacketClickWindow 数据包！
    }

    @Override
    protected boolean checkHotbarKeys(int keyCode) {
        // 在 RTS BuilderScreen 中绝不发送快捷栏交换类的 C0EPacketClickWindow 数据包。
        return false;
    }
}
