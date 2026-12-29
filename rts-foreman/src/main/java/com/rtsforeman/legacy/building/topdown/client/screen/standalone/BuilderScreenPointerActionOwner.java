package com.rtsforeman.legacy.building.topdown.client.screen.standalone;


import com.rtsforeman.legacy.building.topdown.Config;
import com.rtsforeman.legacy.building.topdown.client.bootstrap.ClientKeyMappings;
import com.rtsforeman.legacy.building.topdown.client.network.RtsClientPacketGateway;
import com.rtsforeman.legacy.building.topdown.client.screen.blueprint.*;
import com.rtsforeman.legacy.building.topdown.client.screen.input.CameraInputHandler;
import com.rtsforeman.legacy.building.topdown.client.screen.mode.PlacedBlockRotationGesture;
import com.rtsforeman.legacy.building.topdown.client.screen.mode.PlacementStateWheel;
import com.rtsforeman.legacy.building.topdown.client.service.MiningOperationService;
import com.rtsforeman.legacy.building.topdown.common.build.BuilderMode;
import net.minecraft.client.gui.GuiScreen;
import com.rtsforeman.legacy.building.topdown.platform.math.EnumFacing;
import com.rtsforeman.legacy.building.topdown.platform.math.RayTraceResult;
import com.rtsforeman.legacy.building.topdown.platform.math.Vec3d;
import net.minecraft.util.ChatComponentTranslation;


import static com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreenConstants.*;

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
                // 重构 A4：旋转模式纯客户端操作幽灵投影（零服务端旋转发包！）
                if (origin != null && direction != null) {
                    com.rtsforeman.legacy.building.projection.GhostProjection hitProj =
                            com.rtsforeman.legacy.building.projection.ProjectionManager.get().raycastProjection(
                                    origin.x, origin.y, origin.z, direction.x, direction.y, direction.z, 192.0D);
                    if (hitProj != null) {
                        int step = GuiScreen.isShiftKeyDown() ? -1 : 1;
                        com.rtsforeman.legacy.building.projection.ProjectionManager.get().rotateProjection(hitProj.pos, step, true);
                        return true;
                    }
                }
                // 在旋转模式下点击空气时，也会一并旋转下一次放置的默认朝向！
                int step = GuiScreen.isShiftKeyDown() ? -1 : 1;
                net.minecraftforge.common.util.ForgeDirection next =
                        com.rtsforeman.legacy.building.projection.ProjectionManager.get().rotatePlacementFacing(step);
                String msg = com.rtsforeman.legacy.client.RtsI18n.trf(
                        "gtnhrts.projection.facing_status",
                        "Projection Facing: %s",
                        com.rtsforeman.legacy.building.projection.ProjectionManager.facingLabel(next));
                com.rtsforeman.legacy.building.projection.ProjectionManager.postHudToast(msg);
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
             * 镜头与鼠标控制：
             *   按住 Ctrl + 移动鼠标 -> 镜头旋转
             *   鼠标右键 -> 主操作（放置投影 / 交互）
             *   鼠标中键 -> 镜头平移 / 拾取方块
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
