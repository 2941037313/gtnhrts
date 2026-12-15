package com.gtnhrts.api.ui;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.util.List;

/**
 * Tinkers' Construct 自定义多部件工具与冶炼炉自动化的完整 UI API。
 */
public final class TinkersUiApi {
    private static final TinkersUiApi INSTANCE = new TinkersUiApi();

    private TinkersUiApi() {}

    public static TinkersUiApi get() {
        return INSTANCE;
    }

    public boolean isAvailable() {
        return TinkersRecipeBridge.isAvailable();
    }

    public boolean isSmelteryAvailable() {
        return TinkersRecipeBridge.isSmelteryAvailable();
    }

    public List<TinkersRecipeBridge.ToolSpec> getAvailableTools() {
        return TinkersRecipeBridge.getAvailableToolsNonBlocking();
    }

    public List<TinkersRecipeBridge.MaterialSpec> getAvailableMaterials() {
        return TinkersRecipeBridge.getAvailableMaterialsNonBlocking();
    }

    public TinkersRecipeBridge.MaterialSpec getMaterialSpec(int materialId) {
        return TinkersRecipeBridge.getMaterialSpecNonBlocking(materialId);
    }

    public List<TinkersRecipeBridge.MaterialSpec> getCompatibleMaterialsForSlot(TinkersRecipeBridge.ToolSpec tool, int slotIdx) {
        return TinkersRecipeBridge.getCompatibleMaterialsForSlotNonBlocking(tool, slotIdx);
    }

    public String getSlotLabel(TinkersRecipeBridge.ToolSpec tool, int slotIdx) {
        return TinkersRecipeBridge.getSlotLabel(tool, slotIdx);
    }

    public String getSlotPartKey(TinkersRecipeBridge.ToolSpec tool, int slotIdx) {
        return TinkersRecipeBridge.getSlotPartKey(tool, slotIdx);
    }

    public String getToolCategory(TinkersRecipeBridge.ToolSpec tool) {
        return TinkersRecipeBridge.getToolCategory(tool);
    }

    public int getDefaultMaterialIdForSlot(TinkersRecipeBridge.ToolSpec tool, int slotIdx) {
        return TinkersRecipeBridge.getDefaultMaterialIdForSlot(tool, slotIdx);
    }

    public ItemKey buildCustomToolKey(TinkersRecipeBridge.ToolSpec tool,
                                      int headMat,
                                      int handleMat,
                                      int accessoryMat,
                                      int extraMat) {
        if (tool == null) return null;
        return TinkersRecipeBridge.createCustomToolKey(tool, headMat, handleMat, accessoryMat, extraMat);
    }

    public ItemStack buildCustomToolStack(TinkersRecipeBridge.ToolSpec tool,
                                          int headMat,
                                          int handleMat,
                                          int accessoryMat,
                                          int extraMat) {
        if (tool == null) return null;
        return TinkersRecipeBridge.buildToolStackCached(tool, headMat, handleMat, accessoryMat, extraMat);
    }

    public UiActionResult queueCustomTool(TinkersRecipeBridge.ToolSpec tool,
                                          int headMat,
                                          int handleMat,
                                          int accessoryMat,
                                          int extraMat,
                                          int count) {
        ItemKey key = buildCustomToolKey(tool, headMat, handleMat, accessoryMat, extraMat);
        ItemStack icon = buildCustomToolStack(tool, headMat, handleMat, accessoryMat, extraMat);
        if (key == null) return UiActionResult.fail("INVALID_TOOL", RtsI18n.zhEn("无法构建匠魂工具配置。", "Unable to build Tinkers' tool configuration."));
        int qty = Math.max(1, Math.min(64, count));
        int idx = ProductionQueue.get().addOrIncrement(key, icon, qty);
        // 若配方图或可达性缓存尚未预热，则异步规划新入队的匠魂工具
        // （彻底消除点击时的 1.5s UI 卡顿，同时在预热就绪后仍能立即展开配方树！）。
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (idx >= 0 && idx < ProductionQueue.get().size() && mc != null && mc.thePlayer != null) {
                final ProductionQueue.QueueEntry entry = ProductionQueue.get().getEntries().get(idx);
                final BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                final java.util.Map<ItemKey, Integer> stockSnap = new java.util.LinkedHashMap<>(
                        StationRegistry.get().collectAvailableStock(mc.thePlayer));
                final java.util.List<WorldStation> stationsSnap = new java.util.ArrayList<>(
                        StationRegistry.get().getStationsSortedByDistance(feet));
                final java.util.Map<String, String> pinnedSnap = new java.util.LinkedHashMap<>(
                        ProductionQueue.get().getEffectivePinnedRecipes(entry));
                final ItemKey ufcKey = ItemKeyAdapter.getUniversalFluidCellKey();
                final int targetQty = entry.getCount();
                InGameRecipeSource src = InGameRecipeSource.get();
                if (src.isIndexed() && src.hasCachedReachabilityFor(stockSnap, stationsSnap)) {
                    ProductionPlan plan = ProductionPlanner.plan(
                            entry.target, targetQty, true, stockSnap, stationsSnap, src, pinnedSnap, ufcKey);
                    if (plan != null) {
                        entry.setLastPlan(plan);
                    }
                } else {
                    com.gtnhrts.client.lifecycle.ClientWarmupManager.runWorldAsync("tinkers_plan:" + entry.target.canonicalKey(), new Runnable() {
                        @Override
                        public void run() {
                            try {
                                ProductionPlan plan = ProductionPlanner.plan(
                                        entry.target, targetQty, true, stockSnap, stationsSnap, src, pinnedSnap, ufcKey);
                                if (plan != null) {
                                    entry.setLastPlan(plan);
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
                }
            }
        } catch (Throwable ignored) {}
        return UiActionResult.ok(RtsI18n.zhEn("已加入匠魂工具到队列: ", "Added Tinkers' tool to queue: ") + key.displayName + " x" + qty);
    }

    public UiActionResult craftCustomToolNow(TinkersRecipeBridge.ToolSpec tool,
                                             int headMat,
                                             int handleMat,
                                             int accessoryMat,
                                             int extraMat,
                                             int count) {
        ItemKey key = buildCustomToolKey(tool, headMat, handleMat, accessoryMat, extraMat);
        if (key == null) return UiActionResult.fail("INVALID_TOOL", RtsI18n.zhEn("无法构建匠魂工具配置。", "Unable to build Tinkers' tool configuration."));
        return CraftingUiApi.get().startCraft(key, Math.max(1, Math.min(64, count)));
    }
}
