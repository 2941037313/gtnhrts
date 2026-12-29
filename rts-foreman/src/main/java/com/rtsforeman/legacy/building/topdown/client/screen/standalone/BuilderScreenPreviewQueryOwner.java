package com.rtsforeman.legacy.building.topdown.client.screen.standalone;


import com.rtsforeman.legacy.building.topdown.client.bootstrap.ClientKeyMappings;
import com.rtsforeman.legacy.building.topdown.client.pathfinding.RtsClientPathfinding;
import com.rtsforeman.legacy.building.topdown.client.rendering.util.RenderingUtil;
import com.rtsforeman.legacy.building.topdown.client.screen.blueprint.*;
import com.rtsforeman.legacy.building.topdown.client.screen.handler.ScreenShapeController;
import com.rtsforeman.legacy.building.topdown.client.screen.interaction.InteractionTypes;
import com.rtsforeman.legacy.building.topdown.client.screen.mode.PlacedBlockRotationHandles;
import com.rtsforeman.legacy.building.topdown.client.screen.quickbuild.BuildShape;
import com.rtsforeman.legacy.building.topdown.client.util.RtsClientUiUtil;
import com.rtsforeman.legacy.building.topdown.common.RtsUltimineCollector;
import com.rtsforeman.legacy.building.topdown.common.build.BuilderMode;
import com.rtsforeman.legacy.building.topdown.common.shape.model.ShapeFillMode;
import com.rtsforeman.legacy.building.topdown.client.input.overlay.LegacyGuiGraphics;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.item.ItemStack;
import com.rtsforeman.legacy.building.topdown.platform.block.BlockState;
import com.rtsforeman.legacy.building.topdown.platform.math.EnumFacing;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import com.rtsforeman.legacy.building.topdown.platform.math.RayTraceResult;
import com.rtsforeman.legacy.building.topdown.platform.math.Vec3d;
import org.lwjgl.input.Keyboard;

import java.util.List;
import java.util.Collections;
import net.minecraft.client.resources.I18n;
import net.minecraft.block.material.Material;

import static com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreenConstants.*;

/**
 * BuilderScreen 的PreviewQueryOwner职责所有者。
 *
 * <p>它只处理这一类完整职责，不拥有 Screen 生命周期，也不复制面板状态。</p>
 */
final class BuilderScreenPreviewQueryOwner {
    private final BuilderScreen screen;

    BuilderScreenPreviewQueryOwner(BuilderScreen screen) {
        this.screen = screen;
    }

    BlueprintGhostPreview getBlueprintGhostPreview() {
            if (!screen.isBlueprintPlacementModeLocked() || BlueprintPanel.isCaptureModeActive()) {
                return BlueprintGhostPreview.EMPTY;
            }
            BlockPos anchor = BlueprintPanel.getPinnedAnchor();
            if (anchor == null) {
                anchor = BlueprintPanel.anchorForCursorTarget(
                        screen.cursorPicker.resolveBlueprintAnchor(screen.cursorPicker.pickBlueprintPlacementHit()));
            }
            if (anchor == null) {
                return BlueprintGhostPreview.EMPTY;
            }
            BlueprintGhostPreview preview = BlueprintPanel.createGhostPreview(
                    anchor, BlueprintPanel.getYRotationSteps(), screen.controller);
            if (preview.blocks().isEmpty()) {
                return BlueprintGhostPreview.EMPTY;
            }
            return preview;
        }

    List<BlockPos> collectUltiminePreviewBlocks() {
            if (screen.getMinecraft() == null || screen.getMinecraft().theWorld == null) {
                return Collections.emptyList();
            }
            if (!screen.isQuickBuildRangeDestroyChainMode()) {
                return Collections.emptyList();
            }
            BlockPos seed = screen.controller.getMineProgressPos();
            if (seed == null || com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat
                    .isAirBlock(screen.getMinecraft().theWorld, seed)) {
                RayTraceResult hit = screen.cursorPicker.pickBlockHit();
                if (hit == null) {
                    return Collections.emptyList();
                }
                seed = hit.getBlockPos();
            }
            BlockState seedState = BlockState.fromWorld(screen.getMinecraft().theWorld, seed);
            if (seedState.getMaterial() == Material.air) {
                return Collections.emptyList();
            }
            boolean creative = screen.getMinecraft().thePlayer != null && screen.getMinecraft().thePlayer.capabilities.isCreativeMode;
            List<BlockPos> raw = RtsUltimineCollector.collect(
                    screen.getMinecraft().theWorld,
                    seed,
                    screen.getUltimineLimit(),
                    (pos, state, originalState) -> {
                        if (state.getMaterial() == Material.air
                                || state.getMaterial().isLiquid()
                                || (!creative && state.getBlockHardness(screen.getMinecraft().theWorld, pos) < 0.0F)) {
                            return false;
                        }
                        return state.getBlock() == originalState.getBlock();
                    });
            return screen.filterToBounds(raw);
        }

    List<BlockPos> filterToBounds(List<BlockPos> blocks) {
            if (!screen.controller.hasBounds() || blocks == null || blocks.isEmpty()) {
                return blocks;
            }
            return RenderingUtil.filterBlocksWithinBounds(blocks,
                    screen.controller.getAnchorX(), screen.controller.getAnchorZ(), screen.controller.getMaxRadius());
        }

    boolean isMovePlayerActionMouse(int button) {
            return GuiScreen.isCtrlKeyDown() && ClientKeyMappings.MOVE_PLAYER.getKeyCode() == button - 100;
        }

    boolean isMovePlayerActionKey(int keyCode, int scanCode) {
            return ClientKeyMappings.MOVE_PLAYER.getKeyCode() == keyCode;
        }

    boolean handleMovePlayerActionAt(double mouseX, double mouseY) {
            if (!screen.isWorldArea(mouseX, mouseY)) {
                return true;
            }
            // 移动玩家键位默认是 Ctrl+右键；双击仍保留“飞到目标上方”的精确落点。
            long now = System.currentTimeMillis();
            boolean isDoubleClick = (now - screen.lastCtrlRightClickTime) < screen.CTRL_DOUBLE_CLICK_THRESHOLD_MS;
            screen.lastCtrlRightClickTime = now;

            RayTraceResult hit = screen.cursorPicker.pickBlockHit();
            if (hit != null) {
                if (isDoubleClick) {
                    screen.lastCtrlRightClickTime = 0;
                    RtsClientPathfinding.goToAbove(hit.getBlockPos(), 1);
                } else {
                    RtsClientPathfinding.goTo(hit.getBlockPos());
                }
            }
            return true;
        }

    void enableRtsScissor(LegacyGuiGraphics g, int x1, int y1, int x2, int y2) {
            screen.guiScaleCoordinator.enableScissor(g, x1, y1, x2, y2);
        }

    String trimToWidth(String text, int maxWidth) {
            return RtsClientUiUtil.trimToWidth(screen.font(), text, maxWidth);
        }

    String text(String key, Object... args) {
            return I18n.format(key, args);
        }

    String selectedItemStatusLabel() {
            ItemStack preview = screen.controller.getSelectedItemPreview();
            String label = screen.controller.getSelectedItemLabel();
            if (preview != null && !com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(preview) && preview.isItemStackDamageable()) {
                int max = preview.getMaxDamage();
                int durability = Math.max(0, max - preview.getItemDamage());
                return label + " " + durability + "/" + max;
            }
            return label;
        }

    ItemStack resolveCursorPreview() {
            if (screen.builder3dHud == null || !screen.builder3dHud.isPlacementPreviewAllowed()) {
                return null;
            }
            if (screen.controller.isEmptyHandSelected()) {
                return null;
            }
            if (screen.controller.hasSelectedItem()) {
                return screen.controller.getSelectedItemPreview();
            }
            if (screen.controller.hasSelectedFluid()) {
                return screen.controller.getSelectedFluidPreview();
            }
            return null;
        }

    boolean shouldRenderFunnelCursor() {
            return screen.controller.isEnabled()
                    && screen.controller.getMode() == BuilderMode.FUNNEL
                    && screen.controller.isFunnelEnabled()
                    && !screen.isSearchFocused()
                    && !screen.isMouseOverFloatingWindow(screen.currentMouseX(), screen.currentMouseY());
        }

    Vec3d computeCursorRayDirection() {
            return screen.cursorPicker.computeCursorRayDirection();
        }

    Vec3d currentRayOrigin() {
            return screen.cursorPicker.currentRayOrigin();
        }

    EnumFacing currentCameraHorizontalDirection() {
            if (screen.getMinecraft() != null && screen.getMinecraft().renderViewEntity != null) {
                return EnumFacing.fromAngle(screen.getMinecraft().renderViewEntity.rotationYaw);
            }
            return EnumFacing.NORTH;
        }

    PlacedBlockRotationHandles getRotationHandles() {
            return screen.rotationHandles;
        }

    RayTraceResult pickBlockHit() {
            return screen.cursorPicker.pickBlockHit();
        }

    InteractionTypes.InteractionTarget pickInteractionTarget(boolean includeFluidSource) {
            return screen.cursorPicker.pickInteractionTarget(includeFluidSource);
        }

    ScreenShapeController getShapeController() {
            return screen.shapeController;
        }

    String fillModeLabel(ShapeFillMode mode) {
            return screen.shapeController.fillModeLabel(mode);
        }

    String currentShapeSizeText() {
            return screen.shapeController.currentShapeSizeText();
        }

    String currentShapeCostText() {
            return screen.shapeController.currentShapeCostText();
        }

    String pendingShapeStatusText() {
            return screen.shapeController.pendingShapeStatusText();
        }

    String shapeLabel(BuildShape shape) {
            return screen.shapeController.shapeLabel(shape);
        }

    boolean isAltDown() {
            return Keyboard.isKeyDown(Keyboard.KEY_LMENU)
                    || Keyboard.isKeyDown(Keyboard.KEY_RMENU);
        }

    double currentMouseX() {
            return screen.lastMouseX;
        }

    double currentMouseY() {
            return screen.lastMouseY;
        }

}
