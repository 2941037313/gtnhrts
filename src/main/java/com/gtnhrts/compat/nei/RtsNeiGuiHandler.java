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
            // 按预设方案启用 NEI 左侧书签面板 + 右侧物品网格 + 底部搜索框！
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
            // 拖入展开的自动合成抽屉（或拖入非方块物品）：加入自动合成生产队列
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
            // 将可放置方块/机器拖到 3D 世界区域或收起的底栏上：选中作为虚影投影待放置方块！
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
