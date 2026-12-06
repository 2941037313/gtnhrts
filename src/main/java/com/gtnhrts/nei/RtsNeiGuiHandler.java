package com.gtnhrts.nei;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.projection.ProjectionManager;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionQueue;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController;
import com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen;
import com.rtsbuilding.rtsbuilding.platform.registry.RtsRegistries;
import codechicken.nei.VisiblityData;
import codechicken.nei.api.INEIGuiAdapter;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;

/**
 * Configures GTNH 2.9.0 NEI layout for both unified {@link BuilderScreen} (left NEI Bookmarks +
 * right NEI Item Search Grid + bottom Search Bar) and standalone {@link RtsCommanderGui},
 * and handles Drag &amp; Drop from NEI into the production queue or Ghost Projection selector.
 */
public final class RtsNeiGuiHandler extends INEIGuiAdapter {
    @Override
    public VisiblityData modifyVisiblity(GuiContainer gui, VisiblityData currentVisibility) {
        if (gui instanceof BuilderScreen) {
            boolean show = RtsConfig.uiShowNeiSidebars;
            currentVisibility.showNEI = show;
            currentVisibility.showSearchSection = show;
            currentVisibility.showWidgets = show;
            currentVisibility.showItemSection = show;
            currentVisibility.showItemPanel = show;
            currentVisibility.showBookmarkPanel = show;
            currentVisibility.showSubsetDropdown = false;
            currentVisibility.showUtilityButtons = false;
            currentVisibility.showStateButtons = false;
        } else if (gui instanceof LiquidCommanderScreen) {
            boolean show = RtsConfig.uiShowNeiSidebars;
            currentVisibility.showNEI = show;
            currentVisibility.showSearchSection = show;
            currentVisibility.showWidgets = show;
            currentVisibility.showItemSection = show;
            currentVisibility.showItemPanel = show;
            // Enable NEI Left Bookmark Panel + Right Item Grid + Bottom Search Bar matching the approved preset!
            currentVisibility.showBookmarkPanel = show;
            currentVisibility.showSubsetDropdown = false;
            currentVisibility.showUtilityButtons = false;
            currentVisibility.showStateButtons = false;
        }
        return currentVisibility;
    }

    @Override
    public boolean handleDragNDrop(GuiContainer gui, int mousex, int mousey, ItemStack draggedStack, int button) {
        if (draggedStack == null || draggedStack.getItem() == null) {
            return false;
        }
        if (gui instanceof BuilderScreen) {
            BuilderScreen bs = (BuilderScreen) gui;
            if (mousex < bs.centerLeftX() || mousex >= bs.centerRightX()) {
                return false;
            }
            // Dropped into expanded Auto-Craft drawer (or non-block item): add to Production Queue
            if (bs.getUnifiedDock().contains(mousex, mousey) && bs.getUnifiedDock().isAutoCraftTabActive()
                    || !(draggedStack.getItem() instanceof ItemBlock)) {
                ItemKey key = ItemKeyAdapter.fromRecipeOrNeiStack(draggedStack);
                if (key == null) return false;
                boolean isFluid = key.isFluid() || key.isSmelteryFluid();
                int count = isFluid
                        ? (GuiScreen.isCtrlKeyDown() ? 64000 : (GuiScreen.isShiftKeyDown() ? 16000 : 1000))
                        : (GuiScreen.isCtrlKeyDown() ? 64 : (GuiScreen.isShiftKeyDown() ? 16 : 1));
                ProductionQueue.get().addOrIncrement(key, draggedStack, count);
                bs.onQueueMutatedFromNei();
                draggedStack.stackSize = 0;
                return true;
            }
            // Dropped over 3D world or collapsed dock with a placeable block/machine: select for Ghost Projection!
            selectForProjection(draggedStack);
            draggedStack.stackSize = 0;
            return true;
        }
        if (gui instanceof LiquidCommanderScreen) {
            LiquidCommanderScreen liquidGui = (LiquidCommanderScreen) gui;
            if (!liquidGui.isPointInRtsPanel(mousex, mousey)) {
                return false;
            }
            ItemKey key = ItemKeyAdapter.fromRecipeOrNeiStack(draggedStack);
            if (key == null) return false;

            boolean isFluid = key.isFluid() || key.isSmelteryFluid();
            int count = isFluid
                    ? (GuiScreen.isCtrlKeyDown() ? 64000 : (GuiScreen.isShiftKeyDown() ? 16000 : 1000))
                    : (GuiScreen.isCtrlKeyDown() ? 64 : (GuiScreen.isShiftKeyDown() ? 16 : 1));
            ProductionQueue.get().addOrIncrement(key, draggedStack, count);
            liquidGui.onQueueMutatedFromNei();
            String qtyLbl = isFluid ? (" " + count + " mB") : (" x" + count);
            MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("已加入生产队列", "Added to Queue"),
                    draggedStack.getDisplayName() + qtyLbl, "ok");
            draggedStack.stackSize = 0;
            return true;
        }
        return false;
    }

    static void selectForProjection(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return;
        ResourceLocation id = RtsRegistries.ITEMS.getKey(stack.getItem());
        String itemId = id != null ? id.toString() : "";
        if (itemId.isEmpty()) return;
        ItemStack copy = stack.copy();
        copy.stackSize = 1;
        ClientRtsController.get().selectItemForPlacement(itemId, copy.getDisplayName(), copy);
        String facing = ProjectionManager.facingLabel(ProjectionManager.get().getPlacementFacing());
        String msg = RtsI18n.trf(
                "gtnhrts.nei.selected_proj",
                "Projection Selected: %s [%s] (Right-Click: Place | R: Rotate)",
                copy.getDisplayName(), facing);
        Builder3DHud.postGlobalToast(msg);
    }
}
