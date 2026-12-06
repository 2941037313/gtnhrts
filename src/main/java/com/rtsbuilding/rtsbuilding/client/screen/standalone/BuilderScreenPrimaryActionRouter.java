package com.rtsbuilding.rtsbuilding.client.screen.standalone;

import com.gtnhrts.client.RtsI18n;
import com.rtsbuilding.rtsbuilding.Config;
import com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController;
import com.rtsbuilding.rtsbuilding.client.screen.blueprint.BlueprintPanel;
import com.rtsbuilding.rtsbuilding.client.screen.culling.RtsCullingManager;
import com.rtsbuilding.rtsbuilding.client.screen.handler.ScreenCursorPicker;
import com.rtsbuilding.rtsbuilding.client.screen.handler.ScreenShapeController;
import com.rtsbuilding.rtsbuilding.client.screen.interaction.InteractionTypes;
import com.rtsbuilding.rtsbuilding.client.screen.layout.BottomPanelLayoutTypes;
import com.rtsbuilding.rtsbuilding.client.screen.panel.BottomPanel;
import com.rtsbuilding.rtsbuilding.client.screen.quickbuild.BuildShape;
import com.rtsbuilding.rtsbuilding.common.build.BuilderMode;
import net.minecraft.client.gui.GuiScreen;
import com.rtsbuilding.rtsbuilding.platform.math.BlockPos;
import com.rtsbuilding.rtsbuilding.platform.math.RayTraceResult;

/**
 * RTS 主操作（普通点击或主操作键）的优先级路由。
 *
 * <p>本类负责把一次已归属世界区域的主操作，按既有优先级分发给 GUI 绑定、蓝图捕获、
 * 范围剔除、储存绑定、蓝图放置、选中物品、工具槽或空手交互。它不拥有模式、选择、预览
 * 或网络状态，也不改变任何判定规则；实际副作用仍由 Controller、ShapeController 与
 * BlueprintPanel 执行。</p>
 *
 * <p>这条优先级链曾埋在 BuilderScreen 生命周期中。独立后，Screen 只负责确定“何时触发”，
 * 本类负责确定“交给谁”，便于后续版本共用同一顺序并对交互优先级做集中回归。</p>
 */
final class BuilderScreenPrimaryActionRouter {
    private final BuilderScreenPrimaryActionHost host;
    private final ClientRtsController controller;
    private final BottomPanel bottomPanel;
    private final RtsCullingManager cullingManager;
    private final ScreenShapeController shapeController;
    private final ScreenCursorPicker cursorPicker;
    private final BuilderScreenItemActionHandler itemActions;

    BuilderScreenPrimaryActionRouter(
            BuilderScreenPrimaryActionHost host,
            ClientRtsController controller,
            BottomPanel bottomPanel,
            RtsCullingManager cullingManager,
            ScreenShapeController shapeController,
            ScreenCursorPicker cursorPicker) {
        this.host = host;
        this.controller = controller;
        this.bottomPanel = bottomPanel;
        this.cullingManager = cullingManager;
        this.shapeController = shapeController;
        this.cursorPicker = cursorPicker;
        this.itemActions = new BuilderScreenItemActionHandler(
                host, controller, shapeController);
    }

    boolean run(double mouseX, double mouseY, int mouseButton) {
        host.enforceBlueprintPlacementModeLock();
        if (host.pendingGuiBindSlot() >= 0) {
            return true;
        }
        if (BlueprintPanel.isCaptureModeActive()) {
            if (mouseButton == 0
                    && host.isWorldArea(mouseX, mouseY)) {
                RayTraceResult hit = this.cursorPicker.pickBlockHit();
                BlueprintPanel.handleCaptureWorldAction(
                        hit,
                        this.cursorPicker.currentRayOrigin(),
                        this.cursorPicker.computeCursorRayDirection());
            }
            return true;
        }
        if (host.isInsideBottomPanel(mouseX, mouseY)) {
            return true;
        }
        if (!host.isWorldArea(mouseX, mouseY)) {
            return true;
        }
        if (this.cullingManager.isManagementMode()) {
            return mouseButton == 0 || mouseButton < 0
                    ? host.handleRangeCullingWorldAction(mouseX, mouseY)
                    : false;
        }
        if (this.controller.getMode() == BuilderMode.LINK_STORAGE) {
            this.shapeController.clearShapeBuildSession();
            RayTraceResult hit = this.cursorPicker.pickBlockHit();
            if (hit != null) {
                this.controller.linkStorage(
                        hit.getBlockPos(), mouseButton == 0);
            }
            return true;
        }
        if (this.controller.getMode() == BuilderMode.FUNNEL) {
            this.shapeController.clearShapeBuildSession();
            return true;
        }
        if (this.controller.getMode() == BuilderMode.ROTATE) {
            // Refactored A4 + C9: right-clicking in Rotate Mode opens the 4-way Compass Projection Facing Wheel!
            com.rtsbuilding.rtsbuilding.platform.math.Vec3d origin = this.cursorPicker.currentRayOrigin();
            com.rtsbuilding.rtsbuilding.platform.math.Vec3d dir = this.cursorPicker.computeCursorRayDirection();
            com.gtnhrts.projection.GhostProjection hitProj = (origin != null && dir != null)
                    ? com.gtnhrts.projection.ProjectionManager.get().raycastProjection(
                            origin.x, origin.y, origin.z, dir.x, dir.y, dir.z, 192.0D)
                    : null;
            if (net.minecraft.client.Minecraft.getMinecraft().currentScreen instanceof BuilderScreen) {
                ((BuilderScreen) net.minecraft.client.Minecraft.getMinecraft().currentScreen)
                        .openProjectionFacingWheel(mouseX, mouseY, hitProj);
            }
            return true;
        }
        boolean forcePlace = GuiScreen.isShiftKeyDown();
        boolean rangeDestroyMode = host.isRangeDestroyMode();
        if ((mouseButton == 0 || mouseButton < 0)
                && !rangeDestroyMode
                && host.isAdvancedShapeMode()
                && this.shapeController.clickAdvancedRangeDestroyHandle(
                        this.cursorPicker.currentRayOrigin(),
                        this.cursorPicker.computeCursorRayDirection())) {
            return true;
        }
        if (!rangeDestroyMode && this.shapeController.isAwaitingBatchPlaceConfirm()) {
            if (Config.isKeyboardBatchConfirmEnabled()) {
                if (net.minecraft.client.Minecraft.getMinecraft().currentScreen instanceof BuilderScreen) {
                    BuilderScreen bs = (BuilderScreen) net.minecraft.client.Minecraft.getMinecraft().currentScreen;
                    bs.getBuilder3dHud().showToast(RtsI18n.zhEn(
                            "选区已锁定：按 Enter 确认批量放置投影，或 Esc 取消",
                            "Selection locked: Press Enter to confirm batch projection, or Esc to cancel"));
                }
                return true;
            }
            return this.shapeController.tryConfirmPendingShapeBuild(forcePlace);
        }
        if (BlueprintPanel.hasSelectedBlueprint()) {
            if (BlueprintPanel.hasPinnedPreview()) {
                if (BlueprintPanel.confirmPinnedPreview()) {
                    com.gtnhrts.ui.screen.Builder3DHud.postGlobalToast(
                            RtsI18n.zhEn("已将蓝图加入 3D 投影队列", "Added blueprint to 3D projection queue"));
                }
                return true;
            }
            RayTraceResult blueprintHit = this.cursorPicker.pickBlueprintPlacementHit();
            if (blueprintHit != null) {
                BlockPos anchor = BlueprintPanel.anchorForCursorTarget(
                        this.cursorPicker.resolveBlueprintAnchor(blueprintHit));
                if (anchor != null && BlueprintPanel.pinSelected(anchor)) {
                    com.gtnhrts.ui.screen.Builder3DHud.postGlobalToast(RtsI18n.zhEn(
                            "蓝图已钉选预览：再次右键或按 Enter 确认放置 · R 旋转 · Esc 取消",
                            "Blueprint pinned: R-Click again or press Enter to place · R rotate · Esc cancel"));
                }
            }
            return true;
        }
        // Strictly block placement actions when on an empty RTS hotbar slot or non-placement tool!
        if (net.minecraft.client.Minecraft.getMinecraft().currentScreen instanceof BuilderScreen) {
            BuilderScreen bs = (BuilderScreen) net.minecraft.client.Minecraft.getMinecraft().currentScreen;
            com.gtnhrts.ui.screen.Builder3DHud hud = bs.getBuilder3dHud();
            if (hud == null || !hud.isPlacementPreviewAllowed()) {
                return true;
            }
            if (hud.isMultiblockExpandEnabled()) {
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
                if (hud.hasPinnedMultiblock()) {
                    hud.confirmPinnedMultiblock(mc);
                    return true;
                }
                net.minecraft.item.ItemStack proto = this.controller.resolveProjectionPrototype();
                com.gtnhrts.projection.MultiblockStructureExtractor.MultiblockBlueprint mb =
                        (proto != null && mc != null && mc.theWorld != null)
                                ? com.gtnhrts.projection.MultiblockStructureExtractor.extract(proto, mc.theWorld)
                                : null;
                if (mb != null) {
                    RayTraceResult mbHit = this.cursorPicker.pickBlockHit();
                    if (mbHit != null && mbHit.typeOfHit == RayTraceResult.Type.BLOCK) {
                        com.gtnhrts.baritone.api.BlockPos3 anchor =
                                com.rtsbuilding.rtsbuilding.client.service.BuildPlacementService.resolveTargetBlockPos(
                                        mc.theWorld, mbHit);
                        if (anchor != null) {
                            hud.pinMultiblockAt(anchor, mb);
                            return true;
                        }
                    }
                }
            }
        }
        InteractionTypes.InteractionTarget target =
                this.cursorPicker.pickInteractionTarget(false);
        if (target == null) {
            host.tryUseMainHandItemInAir();
            return true;
        }
        if (this.controller.hasSelectedFluid()) {
            if (target.blockHit() != null) {
                if (rangeDestroyMode) {
                    this.controller.placeSelectedFluid(
                            target.blockHit(), forcePlace,
                            target.rayOrigin(), target.rayDir());
                } else {
                    this.shapeController.placeWithShape(
                            target.blockHit(),
                            forcePlace,
                            target.rayOrigin(),
                            target.rayDir(),
                            mouseY,
                            true,
                            InteractionTypes.PlacementReplayKind.TOOL_SLOT,
                            "",
                            -1);
                }
            }
            return true;
        }
        if (this.controller.hasSelectedItem()) {
            return this.itemActions.runSelectedItem(
                    target, forcePlace, rangeDestroyMode, mouseY);
        }
        if (target.blockHit() != null
                && this.controller.getBuildShape() != BuildShape.BLOCK
                && !rangeDestroyMode
                && host.canUseToolSlotShapeSource()) {
            this.shapeController.placeWithShape(
                    target.blockHit(),
                    forcePlace,
                    target.rayOrigin(),
                    target.rayDir(),
                    mouseY,
                    false,
                    InteractionTypes.PlacementReplayKind.TOOL_SLOT,
                    "",
                    host.selectedToolSlot());
            return true;
        }
        return this.itemActions.runToolOrEmptyHand(target, forcePlace);
    }
}
