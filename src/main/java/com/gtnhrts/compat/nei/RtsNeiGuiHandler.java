package com.gtnhrts.compat.nei;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.building.projection.ProjectionManager;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen;
import com.gtnhrts.building.topdown.platform.registry.RtsRegistries;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.gtnhrts.ui.screen.CommanderLayout;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import codechicken.nei.VisiblityData;
import codechicken.nei.api.INEIGuiAdapter;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;

/**
 * 为统一建造界面 {@link BuilderScreen}（左侧 NEI 书签 + 右侧 NEI 物品搜索网格 + 底部搜索框）
 * 与独立界面 {@link RtsCommanderGui} 配置 GTNH 2.9.0 NEI 布局，
 * 并处理从 NEI 拖拽物品到生产队列或虚影投影选择器的操作。
 */
public final class RtsNeiGuiHandler extends INEIGuiAdapter {
    @Override
    public VisiblityData modifyVisiblity(GuiContainer gui, VisiblityData currentVisibility) {
        if (gui instanceof BuilderScreen || gui instanceof LiquidCommanderScreen) {
            boolean show = (gui instanceof BuilderScreen)
                    ? RtsConfig.uiShowBuilderNeiSidebars
                    : RtsConfig.uiShowNeiSidebars;
            if (!show) {
                currentVisibility.showNEI = false;
                currentVisibility.showSearchSection = false;
                currentVisibility.showWidgets = false;
                currentVisibility.showItemSection = false;
                currentVisibility.showItemPanel = false;
                currentVisibility.showBookmarkPanel = false;
                currentVisibility.showSubsetDropdown = false;
                currentVisibility.showUtilityButtons = false;
                currentVisibility.showStateButtons = false;
            }
            // 启用侧栏时，完整保留 NEI 原生的可见性设置
            // （包括玩家自带的书签开关、顶部物品分类、左上角工具/存档按钮、左下角选项与底部搜索框）。
        }
        return currentVisibility;
    }

    @Override
    public boolean hideItemPanelSlot(GuiContainer gui, int x, int y, int w, int h) {
        if (com.gtnhrts.building.topdown.client.input.overlay.ContainerTools.excludes(gui, x, y, w, h)) return true;
        int[] overlay = com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay.get().avoidRect(gui);
        if (overlay != null && CommanderLayout.rectIntersects(x, y, w, h, overlay[0], overlay[1], overlay[2], overlay[3]))
            return true;
        if (gui instanceof LiquidCommanderScreen) {
            LiquidCommanderScreen screen = (LiquidCommanderScreen) gui;
            int[] panel = screen.getPanelBoundsMc();
            if (CommanderLayout.rectIntersects(x, y, w, h, panel[0], panel[1], panel[2], panel[3])) {
                return true;
            }
            int[] modal = screen.getOverlayAvoidRectMc();
            if (modal != null && CommanderLayout.rectIntersects(x, y, w, h, modal[0], modal[1], modal[2], modal[3])) {
                return true;
            }
        } else if (gui instanceof BuilderScreen) {
            var hud = ((BuilderScreen) gui).getBuilder3dHud();
            int[] modal = hud == null ? null : hud.getOverlayAvoidRectMc();
            if (modal != null && CommanderLayout.rectIntersects(x, y, w, h, modal[0], modal[1], modal[2], modal[3]))
                return true;
            int[] vp = ((BuilderScreen) gui).getCenterViewportBoundsMc();
            if (CommanderLayout.rectIntersects(x, y, w, h, vp[0], vp[1], vp[2], vp[3])) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean handleDragNDrop(GuiContainer gui, int mousex, int mousey, ItemStack draggedStack, int button) {
        if (draggedStack == null || draggedStack.getItem() == null) {
            return false;
        }
        if (com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay.isOpen()) return true;
        if (gui instanceof BuilderScreen) {
            BuilderScreen bs = (BuilderScreen) gui;
            if (bs.getBuilder3dHud() != null && bs.getBuilder3dHud().isOverlayBlocking()) return true;
            if (mousex < bs.centerLeftX() || mousex >= bs.centerRightX()) {
                return false;
            }
            // 拖入展开的自动合成抽屉（或拖入非方块物品）：加入自动合成生产队列
            if (bs.getUnifiedDock().contains(mousex, mousey) && bs.getUnifiedDock().isAutoCraftTabActive()
                    || !(draggedStack.getItem() instanceof ItemBlock)) {
                ItemKey key = ItemKeyAdapter.fromRecipeOrNeiStack(draggedStack);
                if (key == null) return false;
                ProductionQueue.get().addOrIncrement(key, draggedStack, dragCount(key, draggedStack));
                bs.onQueueMutatedFromNei();
                draggedStack.stackSize = 0;
                return true;
            }
            // 将可放置方块/机器拖到 3D 世界区域或收起的底栏上：选中作为虚影投影待放置方块！
            selectForProjection(draggedStack);
            draggedStack.stackSize = 0;
            return true;
        }
        if (gui instanceof LiquidCommanderScreen) {
            LiquidCommanderScreen liquidGui = (LiquidCommanderScreen) gui;
            if (liquidGui.isModalOpen()) return true;
            if (!liquidGui.isPointInRtsPanel(mousex, mousey)) {
                return false;
            }
            ItemKey key = ItemKeyAdapter.fromRecipeOrNeiStack(draggedStack);
            if (key == null) return false;

            if (liquidGui.isPatternEditor()) {
                NeiBridge.openRecipesFor(key, draggedStack.copy());
                draggedStack.stackSize = 0;
                return true;
            }
            if (liquidGui.acceptFacilitySample(key)) {
                draggedStack.stackSize = 0;
                return true;
            }
            boolean isFluid = key.isFluid() || key.isSmelteryFluid();
            int count = dragCount(key, draggedStack);
            ProductionQueue.get().addOrIncrement(key, draggedStack, count);
            liquidGui.onQueueMutatedFromNei();
            String qtyLbl = isFluid ? (" " + count + " L") : (" ×" + count);
            MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("已加入任务列表", "Added to tasks"),
                    draggedStack.getDisplayName() + qtyLbl, "ok");
            draggedStack.stackSize = 0;
            return true;
        }
        return false;
    }

    private static int dragCount(ItemKey key, ItemStack stack) {
        return RtsRecipeButtonHandler.ButtonPolicy.dragCount(GuiScreen.isShiftKeyDown(), GuiScreen.isCtrlKeyDown(),
                stack.getMaxStackSize(), key.isFluid() || key.isSmelteryFluid());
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
