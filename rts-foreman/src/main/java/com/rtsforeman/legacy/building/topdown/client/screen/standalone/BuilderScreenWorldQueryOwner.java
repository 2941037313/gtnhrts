package com.rtsforeman.legacy.building.topdown.client.screen.standalone;


import com.rtsforeman.legacy.building.topdown.client.screen.blueprint.*;
import com.rtsforeman.legacy.building.topdown.client.screen.culling.RtsCullingWorldInput;
import com.rtsforeman.legacy.building.topdown.client.screen.interaction.InteractionTypes;
import com.rtsforeman.legacy.building.topdown.compat.ae2.RtsAe2IconResolver;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.init.Items;
import com.rtsforeman.legacy.building.topdown.platform.block.BlockState;
import net.minecraft.util.ResourceLocation;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import com.rtsforeman.legacy.building.topdown.platform.math.MathHelper;
import com.rtsforeman.legacy.building.topdown.platform.math.RayTraceResult;
import com.rtsforeman.legacy.building.topdown.platform.registry.RtsRegistries;


import static com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreenConstants.*;

/**
 * BuilderScreen 的WorldQueryOwner职责所有者。
 *
 * <p>它只处理这一类完整职责，不拥有 Screen 生命周期，也不复制面板状态。</p>
 */
final class BuilderScreenWorldQueryOwner {
    private final BuilderScreen screen;

    BuilderScreenWorldQueryOwner(BuilderScreen screen) {
        this.screen = screen;
    }

    boolean tryUseMainHandItemInAir() {
            if (!screen.canUseMainHandItemInAir()) {
                return false;
            }
            InteractionTypes.InteractionTarget target = screen.cursorPicker.pickItemAirInteractionTarget();
            if (target == null || target.blockHit() == null) {
                return false;
            }
            screen.shapeController.clearShapeBuildSession();
            screen.controller.useItemInAirWithToolSlot(
                    target.blockHit(),
                    screen.getSelectedToolSlot(),
                    target.rayOrigin(),
                    target.rayDir());
            return true;
        }

    boolean handleRangeCullingSelectionClick(double mouseX, double mouseY, int button) {
            if (button != 0 || !screen.cullingManager.isManagementMode() || !screen.isWorldArea(mouseX, mouseY)) {
                return false;
            }
            return screen.handleRangeCullingWorldAction(mouseX, mouseY);
        }

    boolean handleRangeCullingWorldAction(double mouseX, double mouseY) {
            if (!screen.cullingManager.isManagementMode() || !screen.isWorldArea(mouseX, mouseY)) {
                return false;
            }
            return RtsCullingWorldInput.handleWorldAction(screen.cullingManager, screen.cursorPicker);
        }

    void blurSearchFocus() {
            boolean blurred = false;
            if (screen.searchBox != null && screen.searchBox.isFocused()) {
                screen.searchBox.setFocused(false);
                blurred = true;
            }
            if (screen.craftSearchBox != null && screen.craftSearchBox.isFocused()) {
                screen.craftSearchBox.setFocused(false);
                blurred = true;
            }
            if (blurred) {
            }
        }

    void focusStorageSearchBox() {
            if (screen.craftSearchBox != null && screen.craftSearchBox.isFocused()) {
                screen.craftSearchBox.setFocused(false);
            }
            if (screen.searchBox != null) {
                screen.searchBox.setFocused(true);
            }
        }

    void focusCraftSearchBox() {
            if (screen.searchBox != null && screen.searchBox.isFocused()) {
                screen.searchBox.setFocused(false);
            }
            if (screen.craftSearchBox != null) {
                screen.craftSearchBox.setFocused(true);
            }
        }

    boolean isWorldArea(double mouseX, double mouseY) {
            int bottomLimit = (com.rtsforeman.legacy.RtsConfig.uiShowBuilderNeiSidebars && com.rtsforeman.legacy.compat.nei.NeiBridge.isNeiVisible())
                    ? (screen.height - com.rtsforeman.legacy.ui.planner.UnifiedCommandDock.NEI_SEARCH_BAR_CLEARANCE)
                    : screen.height;
            return mouseX >= screen.centerLeftX()
                    && mouseX < screen.centerRightX()
                    && mouseY >= 0.0D
                    && mouseY < bottomLimit
                    && !screen.builder3dHud.containsMc(mouseX, mouseY)
                    && !screen.blueprintNameWindowPanel.isOpen();
        }

    int getBottomY() {
            return screen.height - com.rtsforeman.legacy.ui.planner.UnifiedCommandDock.NEI_SEARCH_BAR_CLEARANCE;
        }

    int getFloatingPanelAvailableHeight(int panelY) {
            return Math.max(0, screen.getBottomY() - panelY - 6);
        }

    boolean isInsideBottomPanel(double mouseX, double mouseY) {
            return screen.builder3dHud.containsMc(mouseX, mouseY);
        }

    boolean isSearchFocused() {
            return com.rtsforeman.legacy.compat.nei.NeiBridge.isSearchFieldFocused()
                    || screen.builder3dHud.hasFocusedInput()
                    || screen.isBlueprintSearchFocused()
                    || (screen.searchBox != null && screen.searchBox.isFocused())
                    || (screen.craftSearchBox != null && screen.craftSearchBox.isFocused());
        }

    int getSelectedToolSlot() {
            if (screen.getMinecraft() == null || screen.getMinecraft().thePlayer == null) {
                return 0;
            }
            return MathHelper.clamp(screen.getMinecraft().thePlayer.inventory.currentItem, 0, 8);
        }

    ItemStack getSelectedToolStack() {
            if (screen.getMinecraft() == null || screen.getMinecraft().thePlayer == null) {
                return null;
            }
            return screen.getMinecraft().thePlayer.inventory.getStackInSlot(screen.getSelectedToolSlot());
        }

    String resolveGuiBindingItemId(RayTraceResult hit) {
            if (hit == null || screen.getMinecraft() == null || screen.getMinecraft().theWorld == null) {
                return "";
            }
            BlockPos pos = hit.getBlockPos();
            if (!com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat.isBlockLoaded(screen.getMinecraft().theWorld, pos)) {
                return "";
            }
            BlockState state = BlockState.fromWorld(screen.getMinecraft().theWorld, pos);
            ItemStack preview = state.getBlock().getPickBlock(
                    hit.toNative(), screen.getMinecraft().theWorld,
                    pos.getX(), pos.getY(), pos.getZ(), screen.getMinecraft().thePlayer);
            if (com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(preview)) {
                preview = new ItemStack(Item.getItemFromBlock(state.getBlock()));
            }
            if (com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(preview) || preview.getItem() == null) {
                return RtsAe2IconResolver.resolveGuiBindingIconItemId(screen.getMinecraft().theWorld, pos, hit.sideHit, "");
            }
            ResourceLocation id = RtsRegistries.ITEMS.getKey(preview.getItem());
            return id == null ? "" : id.toString();
        }

    boolean canUseToolSlotShapeSource() {
            if (screen.controller.hasSelectedItem() || screen.controller.hasSelectedFluid() || screen.controller.isEmptyHandSelected()) {
                return false;
            }
            ItemStack stack = screen.getSelectedToolStack();
            return !com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(stack) && stack.getItem() instanceof ItemBlock;
        }

    boolean tryAssignQuickSlotFromToolSelection(int pinIndex) {
            if (screen.getMinecraft() == null || screen.getMinecraft().thePlayer == null) {
                return false;
            }
            if (screen.controller.isEmptyHandSelected()) {
                return false;
            }
            int slot = screen.bottomPanel.hoveredToolSlot >= 0 ? screen.bottomPanel.hoveredToolSlot : screen.getSelectedToolSlot();
            slot = MathHelper.clamp(slot, 0, 8);
            ItemStack stack = screen.getMinecraft().thePlayer.inventory.getStackInSlot(slot);
            if (com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(stack)) {
                return false;
            }
            screen.controller.assignQuickSlotFromToolItem(pinIndex, stack);
            return true;
        }

    void setSelectedToolSlot(int slot) {
            if (screen.getMinecraft() == null || screen.getMinecraft().thePlayer == null) {
                return;
            }
            screen.getMinecraft().thePlayer.inventory.currentItem = MathHelper.clamp(slot, 0, 8);
        }

    boolean hasMainHandItem() {
            return screen.getMinecraft() != null
                    && screen.getMinecraft().thePlayer != null
                    && !com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(
                            screen.getMinecraft().thePlayer.getHeldItem());
        }

    boolean isAltDownForInput() {
            return screen.isAltDown();
        }

}
