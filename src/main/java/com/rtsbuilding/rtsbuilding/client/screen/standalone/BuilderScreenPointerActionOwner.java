package com.rtsbuilding.rtsbuilding.client.screen.standalone;


import com.rtsbuilding.rtsbuilding.Config;
import com.rtsbuilding.rtsbuilding.client.bootstrap.ClientKeyMappings;
import com.rtsbuilding.rtsbuilding.client.network.RtsClientPacketGateway;
import com.rtsbuilding.rtsbuilding.client.screen.blueprint.*;
import com.rtsbuilding.rtsbuilding.client.screen.input.CameraInputHandler;
import com.rtsbuilding.rtsbuilding.client.screen.mode.PlacedBlockRotationGesture;
import com.rtsbuilding.rtsbuilding.client.screen.mode.PlacementStateWheel;
import com.rtsbuilding.rtsbuilding.client.service.MiningOperationService;
import com.rtsbuilding.rtsbuilding.common.build.BuilderMode;
import net.minecraft.client.gui.GuiScreen;
import com.rtsbuilding.rtsbuilding.platform.math.EnumFacing;
import com.rtsbuilding.rtsbuilding.platform.math.RayTraceResult;
import com.rtsbuilding.rtsbuilding.platform.math.Vec3d;
import net.minecraft.util.ChatComponentTranslation;


import static com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreenConstants.*;

/**
 * BuilderScreen 的PointerActionOwner职责所有者。
 *
 * <p>它只处理这一类完整职责，不拥有 Screen 生命周期，也不复制面板状态。</p>
 */
final class BuilderScreenPointerActionOwner {
    private final BuilderScreen screen;

    BuilderScreenPointerActionOwner(BuilderScreen screen) {
        this.screen = screen;
    }

    void selectPlacementStateFromWheel(
                PlacementStateWheel.PlacementChoice choice, int button) {
            screen.controller.copyPlacementState(choice.state());
            screen.closePlacementStateWheel();
            screen.placementStateWheelConsumedMouseButton = button;
        }

    void closePlacementStateWheelFromPointer(int button) {
            screen.closePlacementStateWheel();
            screen.placementStateWheelConsumedMouseButton = button;
        }

    void selectModeFromWheelPointer(BuilderMode selectedMode, int button) {
            screen.selectModeFromWheel(selectedMode);
            screen.modeWheel.close();
            screen.modeWheelConsumedMouseButton = button;
        }

    void closeModeWheelFromPointer(int button) {
            screen.modeWheel.close();
            screen.modeWheelConsumedMouseButton = button;
        }

    boolean handleBlueprintCaptureClicks(double mouseX, double mouseY, int button) {
            if (!BlueprintPanel.isCaptureModeActive()) {
                return false;
            }
            if (button == 0) {
                screen.cameraInput.stopActiveMining();
                if (screen.isWorldArea(mouseX, mouseY)) {
                    RayTraceResult hit = screen.cursorPicker.pickBlockHit();
                    BlueprintPanel.handleCaptureWorldAction(
                            hit,
                            screen.cursorPicker.currentRayOrigin(),
                            screen.cursorPicker.computeCursorRayDirection());
                }
                return true;
            }
            if (button == 1 || button == 2) {
                return false;
            }
            return true;
        }

    boolean handleHomeSelectionClicks(double mouseX, double mouseY, int button) {
            if (!screen.controller.isHomeSelectionMode()) {
                return false;
            }
            if (button == 0 && screen.isWorldArea(mouseX, mouseY)) {
                RayTraceResult hit = screen.cursorPicker.pickBlockHit();
                if (hit != null) {
                    screen.controller.setHome(hit.getBlockPos());
                }
                return true;
            }
            if (button == 1 || button == 2) {
                RtsClientPacketGateway.sendToggleCamera(screen.controller.isStartCameraAtPlayerHead());
                return true;
            }
            return true;
        }

    boolean handleOverlayClicks(double mouseX, double mouseY, int button) {
            if (screen.handleFloatingWindowClick(mouseX, mouseY, button)) {
                screen.submitCraftQuantityWindowIfReady();
                return true;
            }
            return false;
        }

    boolean handleAreaMineClickBlock(double mouseX, double mouseY, int button) {
            if (BlueprintPanel.isCaptureModeActive()) {
                return false;
            }
            if (screen.controller.getAreaMinePhase() == MiningOperationService.AREA_MINE_PHASE_NONE) {
                return false;
            }
            if (screen.isWorldArea(mouseX, mouseY) && !CameraInputHandler.isBreakActionMouse(button)) {
                return true;
            }
            return false;
        }

    boolean handleLeftClickInteractions(double mouseX, double mouseY, int button) {
            if (button != 0) {
                return false;
            }
            screen.enforceBlueprintPlacementModeLock();
            if (screen.builder3dHud.containsMc(mouseX, mouseY)) {
                return true;
            }
            if (screen.isWorldArea(mouseX, mouseY)
                    && screen.controller.getMode() == BuilderMode.ROTATE) {
                Vec3d origin = screen.cursorPicker.currentRayOrigin();
                Vec3d direction = screen.cursorPicker.computeCursorRayDirection();
                // Refactored A4: Rotate Mode operates purely on Ghost Projections (zero server rotate packets!)
                if (origin != null && direction != null) {
                    com.gtnhrts.projection.GhostProjection hitProj =
                            com.gtnhrts.projection.ProjectionManager.get().raycastProjection(
                                    origin.x, origin.y, origin.z, direction.x, direction.y, direction.z, 192.0D);
                    if (hitProj != null) {
                        int step = GuiScreen.isShiftKeyDown() ? -1 : 1;
                        com.gtnhrts.projection.ProjectionManager.get().rotateProjection(hitProj.pos, step, true);
                        return true;
                    }
                }
                // Clicking empty air in Rotate Mode rotates the next placement facing too!
                int step = GuiScreen.isShiftKeyDown() ? -1 : 1;
                net.minecraftforge.common.util.ForgeDirection next =
                        com.gtnhrts.projection.ProjectionManager.get().rotatePlacementFacing(step);
                String msg = com.gtnhrts.client.RtsI18n.trf(
                        "gtnhrts.projection.facing_status",
                        "Projection Facing: %s",
                        com.gtnhrts.projection.ProjectionManager.facingLabel(next));
                com.gtnhrts.projection.ProjectionManager.postHudToast(msg);
                screen.shapeController.clearShapeBuildSession();
                return true;
            }
            return false;
        }

    boolean handleWorldClickActions(double mouseX, double mouseY, int button) {
            if (screen.handleAdvancedShapeHandleClick(mouseX, mouseY, button)) {
                return true;
            }
            if (screen.handleBatchConfirmMouse(mouseX, mouseY, button)) {
                return true;
            }
            if (CameraInputHandler.isBreakActionMouse(button)
                    && CameraInputHandler.canStartBreakActionOnMouse(button)
                    && screen.cameraInput.startMiningAt(mouseX, mouseY, button, false)) {
                return true;
            }
            boolean primaryMouse = CameraInputHandler.isPrimaryActionMouse(button);
            boolean panMouse = CameraInputHandler.isPanDragActionMouse(button);
            boolean pickMouse = CameraInputHandler.isPickBlockActionMouse(button);
            if (primaryMouse
                    && screen.controller.getMode() == BuilderMode.FUNNEL
                    && !screen.isMovePlayerActionMouse(button)
                    && screen.isWorldArea(mouseX, mouseY)) {
                screen.beginFunnelMouseHold(button);
            }
            /*
             * Camera controls:
             *   Hold Ctrl + Move Mouse -> camera rotation
             *   Right button -> primary action (place projection / interact)
             *   Middle button -> camera pan / pick block
             */
            if (primaryMouse) {
                if (screen.isSearchFocused()) {
                    screen.blurSearchFocus();
                }
                if (screen.builder3dHud.containsMc(mouseX, mouseY)) {
                    return true;
                }
                if (!screen.isWorldArea(mouseX, mouseY)) {
                    return false;
                }
                if (screen.isMovePlayerActionMouse(button)) {
                    return screen.handleMovePlayerActionAt(mouseX, mouseY);
                }
                screen.cameraInput.beginRightPress(mouseX, mouseY, button, true);
                return true;
            }
            if ((panMouse || pickMouse) && screen.isWorldArea(mouseX, mouseY)) {
                screen.cameraInput.beginMiddlePress(true, button, panMouse, pickMouse);
                return true;
            }
            return false;
        }

    boolean handleAdvancedShapeHandleClick(double mouseX, double mouseY, int button) {
            if (button != 0
                    || !screen.isAdvancedShapeMode()
                    || !screen.isWorldArea(mouseX, mouseY)
                    || screen.isMouseOverFloatingWindow(mouseX, mouseY)) {
                return false;
            }
            return screen.shapeController.clickAdvancedRangeDestroyHandle(
                    screen.cursorPicker.currentRayOrigin(),
                    screen.cursorPicker.computeCursorRayDirection());
        }

    boolean handleBatchConfirmMouse(double mouseX, double mouseY, int button) {
            if (!Config.isKeyboardBatchConfirmEnabled() || !screen.isWorldArea(mouseX, mouseY) || screen.isSearchFocused()) {
                return false;
            }
            if (screen.shapeController.isAwaitingBatchDestroyConfirm()
                    && ClientKeyMappings.CONFIRM_BATCH_DESTROY.getKeyCode() == button - 100) {
                screen.shapeController.tryConfirmPendingRangeDestroy();
                return true;
            }
            if (screen.shapeController.isAwaitingBatchPlaceConfirm()
                    && ClientKeyMappings.CONFIRM_BATCH_PLACE.getKeyCode() == button - 100) {
                screen.shapeController.tryConfirmPendingShapeBuild(GuiScreen.isShiftKeyDown());
                return true;
            }
            return false;
        }

}
