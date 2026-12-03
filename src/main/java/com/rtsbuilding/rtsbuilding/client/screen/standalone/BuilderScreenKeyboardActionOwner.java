package com.rtsbuilding.rtsbuilding.client.screen.standalone;


import com.rtsbuilding.rtsbuilding.Config;
import com.rtsbuilding.rtsbuilding.client.bootstrap.ClientKeyMappings;
import com.rtsbuilding.rtsbuilding.client.network.RtsClientPacketGateway;
import com.rtsbuilding.rtsbuilding.client.screen.blueprint.*;
import com.rtsbuilding.rtsbuilding.client.screen.layout.BottomPanelLayoutTypes;
import com.rtsbuilding.rtsbuilding.client.screen.mode.PlacedBlockRotationGesture;
import com.rtsbuilding.rtsbuilding.client.screen.quickbuild.BuildShape;
import com.rtsbuilding.rtsbuilding.client.screen.selection.RtsSelectionNudge;
import com.rtsbuilding.rtsbuilding.client.service.MiningOperationService;
import com.rtsbuilding.rtsbuilding.common.build.BuilderMode;
import net.minecraft.client.gui.GuiScreen;
import com.rtsbuilding.rtsbuilding.platform.math.EnumFacing;
import org.lwjgl.input.Keyboard;
import net.minecraft.client.settings.KeyBinding;


import static com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreenConstants.*;

/**
 * BuilderScreen 的KeyboardActionOwner职责所有者。
 *
 * <p>它只处理这一类完整职责，不拥有 Screen 生命周期，也不复制面板状态。</p>
 */
final class BuilderScreenKeyboardActionOwner {
    private final BuilderScreen screen;

    BuilderScreenKeyboardActionOwner(BuilderScreen screen) {
        this.screen = screen;
    }

    void closePlacementStateWheelFromKey() {
            screen.closePlacementStateWheel();
        }

    boolean handleBlueprintKeys(int keyCode, int scanCode, int modifiers) {
            if (BlueprintPanel.isCaptureModeActive() && BlueprintPanel.keyPressed(keyCode, scanCode, screen.controller)) {
                return true;
            }
            if (BlueprintPanel.isPlacementSessionActive() && BlueprintPanel.keyPressed(keyCode, scanCode, screen.controller)) {
                return true;
            }
            if (screen.unifiedDock.isBlueprintTabActive()
                    && screen.unifiedDock.keyPressed(keyCode, scanCode)) {
                return true;
            }
            return false;
        }

    boolean handleHomeSelectionKey(int keyCode) {
            if (!screen.controller.isHomeSelectionMode()) {
                return false;
            }
        if (keyCode == Keyboard.KEY_ESCAPE) {
                RtsClientPacketGateway.sendToggleCamera(screen.controller.isStartCameraAtPlayerHead());
            }
            return true;
        }

    boolean handleOverlayKeys(int keyCode, int scanCode, int modifiers) {
            if (screen.floatingWindowLayer.keyPressed(keyCode, scanCode, modifiers)) {
                screen.submitCraftQuantityWindowIfReady();
                return true;
            }
            return false;
        }

    boolean handleWorldInteractionKeys(int keyCode, int scanCode, int modifiers) {
            if (screen.cullingManager.isManagementMode()) {
                return true;
            }
            // While area mine selection is active, block all world interaction keys except the break key
            if (!BlueprintPanel.isCaptureModeActive()
                    && screen.controller.getAreaMinePhase() != MiningOperationService.AREA_MINE_PHASE_NONE) {
            if (!matches(ClientKeyMappings.ACTION_BREAK, keyCode)) {
                    return true;
                }
            }
        if (screen.pendingGuiBindSlot >= 0 && keyCode == Keyboard.KEY_ESCAPE) {
                screen.pendingGuiBindSlot = -1;
                return true;
            }
        if (GuiScreen.isCtrlKeyDown() && keyCode == Keyboard.KEY_Z) {
                return screen.shapeController.undoLastPlacementBatch();
            }
            // Alt+Space: toggle creative flight for the player entity in RTS mode
        if (!screen.isSearchFocused() && screen.isAltDownForInput() && keyCode == Keyboard.KEY_SPACE) {
                if (screen.rtsFlightToggleCooldownTicks <= 0) {
                    screen.rtsFlightToggleCooldownTicks = 10;
                    screen.handleRtsFlightToggle();
                }
                return true;
            }
            if (!screen.isSearchFocused() && screen.cameraInput.updateCameraVerticalHeldState(keyCode, scanCode, true)) {
                return true;
            }
            if (!screen.isSearchFocused() && screen.handlePlacedBlockRotationKey(keyCode)) {
                return true;
            }
            if (!screen.isSearchFocused() && screen.handleBatchConfirmKey(keyCode, scanCode)) {
                return true;
            }
        if (!screen.isSearchFocused() && matches(ClientKeyMappings.ACTION_BREAK, keyCode)) {
                if (screen.cameraInput.startMiningAt(screen.currentMouseX(), screen.currentMouseY(), -1, true)) {
                    return true;
                }
            }
        if (!screen.isSearchFocused() && matches(ClientKeyMappings.PICK_BLOCK, keyCode)) {
                if (screen.isWorldArea(screen.currentMouseX(), screen.currentMouseY())) {
                    screen.cameraInput.tryPickHoveredBlockForPlacement();
                }
                return true;
            }
            if (!screen.isSearchFocused() && screen.isMovePlayerActionKey(keyCode, scanCode)) {
                return screen.handleMovePlayerActionAt(screen.currentMouseX(), screen.currentMouseY());
            }
        if (!screen.isSearchFocused() && matches(ClientKeyMappings.ACTION_PRIMARY, keyCode)) {
                return screen.runPrimaryActionAt(screen.currentMouseX(), screen.currentMouseY());
            }
            if (!screen.isSearchFocused() && matches(ClientKeyMappings.ROTATE_SHAPE, keyCode)
                    && !GuiScreen.isCtrlKeyDown()) {
                // Alt+R opens the 4-way Compass Projection Facing Wheel (C9)!
                if (screen.isAltDownForInput()) {
                    com.gtnhrts.projection.GhostProjection hovered = null;
                    if (screen.isWorldArea(screen.currentMouseX(), screen.currentMouseY())) {
                        com.rtsbuilding.rtsbuilding.platform.math.Vec3d origin = screen.currentRayOrigin();
                        com.rtsbuilding.rtsbuilding.platform.math.Vec3d dir = screen.computeCursorRayDirection();
                        if (origin != null && dir != null) {
                            hovered = com.gtnhrts.projection.ProjectionManager.get().raycastProjection(
                                    origin.x, origin.y, origin.z, dir.x, dir.y, dir.z, 192.0D);
                        }
                    }
                    screen.openProjectionFacingWheel(screen.currentMouseX(), screen.currentMouseY(), hovered);
                    return true;
                }
                int step = GuiScreen.isShiftKeyDown() ? -1 : 1;
                com.gtnhrts.ui.screen.Builder3DHud hud = screen.getBuilder3dHud();
                if (hud != null && hud.isMultiblockExpandEnabled()) {
                    net.minecraft.item.ItemStack proto = screen.controller.resolveProjectionPrototype();
                    net.minecraft.client.Minecraft mcLive = net.minecraft.client.Minecraft.getMinecraft();
                    if (hud.hasPinnedMultiblock()
                            || (proto != null && mcLive != null && mcLive.theWorld != null
                                    && com.gtnhrts.projection.MultiblockStructureExtractor.extract(proto, mcLive.theWorld) != null)) {
                        hud.rotateMultiblock(step);
                        return true;
                    }
                }
                // 1. Hovering an already-placed Ghost Projection? Rotate THAT projection's facing in-place!
                if (screen.isWorldArea(screen.currentMouseX(), screen.currentMouseY())) {
                    com.rtsbuilding.rtsbuilding.platform.math.Vec3d origin = screen.currentRayOrigin();
                    com.rtsbuilding.rtsbuilding.platform.math.Vec3d dir = screen.computeCursorRayDirection();
                    if (origin != null && dir != null) {
                        com.gtnhrts.projection.GhostProjection hitProj =
                                com.gtnhrts.projection.ProjectionManager.get().raycastProjection(
                                        origin.x, origin.y, origin.z, dir.x, dir.y, dir.z, 192.0D);
                        if (hitProj != null) {
                            com.gtnhrts.projection.ProjectionManager.get().rotateProjection(hitProj.pos, step, true);
                            return true;
                        }
                    }
                }
                // 2. Rotate live placement facing (N/E/S/W) immediately before placing!
                net.minecraftforge.common.util.ForgeDirection nextFacing =
                        com.gtnhrts.projection.ProjectionManager.get().rotatePlacementFacing(step);
                if (step < 0) {
                    screen.controller.rotatePlacementCounterClockwise();
                } else {
                    screen.controller.rotatePlacementClockwise();
                }
                if (screen.controller.getBuildShape() != BuildShape.BLOCK) {
                    screen.shapeController.rotateShapeByStep(step);
                }
                String msg = com.gtnhrts.client.RtsI18n.trf(
                        "gtnhrts.projection.facing_status",
                        "Projection Facing: %s",
                        com.gtnhrts.projection.ProjectionManager.facingLabel(nextFacing));
                com.gtnhrts.projection.ProjectionManager.postHudToast(msg);
                return true;
            }
            if (!screen.isSearchFocused() && screen.handleModeKeyPressed(keyCode, scanCode)) {
                return true;
            }
            return false;
        }

    boolean handlePlacedBlockRotationKey(int keyCode) {
            if (screen.controller.getMode() != BuilderMode.ROTATE
                    || !screen.rotationHandles.hasTarget()
                    || screen.getMinecraft() == null
                || screen.getMinecraft().theWorld == null) {
                return false;
            }
            PlacedBlockRotationGesture gesture =
                    PlacedBlockRotationGesture.fromKey(keyCode);
            if (gesture == null) {
                return false;
            }
        EnumFacing cameraForward = screen.currentCameraHorizontalDirection();
            boolean supported = screen.rotationHandles.arcs(
                screen.getMinecraft().theWorld, cameraForward)
                    .stream()
                    .anyMatch(arc -> arc.gesture() == gesture);
            if (supported && screen.rotationHandles.targetPos() != null) {
                screen.controller.rotateBlockStep(
                        screen.rotationHandles.targetPos(),
                        gesture.axisDirection(cameraForward),
                        gesture.quarterTurns());
            }
            return true;
        }

    boolean handleSelectionBoxKeys(int keyCode, int scanCode, int modifiers) {
            if (screen.isSearchFocused()) {
                return false;
            }
            if (screen.cullingManager.isManagementMode() && screen.cullingManager.handleKey(keyCode, scanCode, modifiers)) {
                return true;
            }
            RtsSelectionNudge.Delta delta = RtsSelectionNudge.fromKey(keyCode, scanCode);
            if (delta == null) {
                return false;
            }
            if (screen.cullingManager.isManagementMode()) {
                screen.cullingManager.nudgeSelectedBox(delta.dx(), delta.dy(), delta.dz());
                return true;
            }
            if (screen.shapeController.nudgeCurrentShapeSelection(delta.dx(), delta.dy(), delta.dz())) {
                return true;
            }
            return false;
        }

    boolean handleBatchConfirmKey(int keyCode, int scanCode) {
            if (!Config.isKeyboardBatchConfirmEnabled()) {
                return false;
            }
            if (screen.shapeController.isAwaitingBatchDestroyConfirm()
                    && matches(ClientKeyMappings.CONFIRM_BATCH_DESTROY, keyCode)) {
                screen.shapeController.tryConfirmPendingRangeDestroy();
                return true;
            }
            if (screen.shapeController.isAwaitingBatchPlaceConfirm()
                    && matches(ClientKeyMappings.CONFIRM_BATCH_PLACE, keyCode)) {
            screen.shapeController.tryConfirmPendingShapeBuild(GuiScreen.isShiftKeyDown());
                return true;
            }
            return false;
        }

    boolean handleSearchFocusKeys(int keyCode, int scanCode, int modifiers) {
        if (screen.isSearchFocused() && keyCode == Keyboard.KEY_ESCAPE) {
                if (screen.searchBox != null && screen.searchBox.isFocused()) {
                screen.searchBox.setText("");
                    screen.bottomPanel.handleStorageSearchChanged("");
                    screen.blurSearchFocus();
                    return true;
                }
                if (screen.craftSearchBox != null && screen.craftSearchBox.isFocused()) {
                    screen.bottomPanel.craftSearchDraft = "";
                screen.craftSearchBox.setText("");
                    screen.controller.setCraftablesSearch("");
                    screen.blurSearchFocus();
                    return true;
                }
                return true;
            }
            if (screen.searchBox != null && screen.searchBox.isFocused()) {
            if (screen.searchBox.textboxKeyTyped((char) 0, keyCode)) {
                screen.bottomPanel.handleStorageSearchChanged(screen.searchBox.getText());
                }
                return true;
            }
            if (screen.craftSearchBox != null && screen.craftSearchBox.isFocused()) {
            if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
                    screen.bottomPanel.applyCraftSearchDraft();
                    screen.blurSearchFocus();
                    return true;
                }
            screen.craftSearchBox.textboxKeyTyped((char) 0, keyCode);
                return true;
            }
            return false;
        }

    boolean handleToolSlotKeys(int keyCode, int scanCode, int modifiers) {
        // Removed B4/B5 RTS hotbar & pin-slot hotkeys (replaced by NEI Bookmarks & NEI Item Grid!)
        return false;
    }

    boolean handleSensitivityKeys(int keyCode, int scanCode) {
            if (matches(ClientKeyMappings.DECREASE_SENSITIVITY, keyCode)) {
                screen.controller.decreaseRotateSensitivity();
                return true;
            }
            if (matches(ClientKeyMappings.INCREASE_SENSITIVITY, keyCode)) {
                screen.controller.increaseRotateSensitivity();
                return true;
            }
            return false;
    }

    private static boolean matches(KeyBinding binding, int keyCode) {
        return binding != null && binding.getKeyCode() == keyCode;
    }

}
