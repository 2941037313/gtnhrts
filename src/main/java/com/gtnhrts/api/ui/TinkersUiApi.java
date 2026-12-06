package com.gtnhrts.api.ui;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.ProductionQueue;
import com.gtnhrts.tinkers.TinkersRecipeBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.util.List;

/**
 * Complete UI API for Tinkers' Construct custom multi-part tool &amp; smeltery automation.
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
        // Plan the newly queued Tinkers tool asynchronously if recipe graph / reachability is cold
        // (eliminating the 1.5s UI click freeze while still expanding the Recipe Tree immediately once warm!).
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (idx >= 0 && idx < ProductionQueue.get().size() && mc != null && mc.thePlayer != null) {
                final ProductionQueue.QueueEntry entry = ProductionQueue.get().getEntries().get(idx);
                final com.gtnhrts.baritone.api.BlockPos3 feet = com.gtnhrts.baritone.control.InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                final java.util.Map<ItemKey, Integer> stockSnap = new java.util.LinkedHashMap<>(
                        com.gtnhrts.world.StationRegistry.get().collectAvailableStock(mc.thePlayer));
                final java.util.List<com.gtnhrts.world.WorldStation> stationsSnap = new java.util.ArrayList<>(
                        com.gtnhrts.world.StationRegistry.get().getStationsSortedByDistance(feet));
                final java.util.Map<String, String> pinnedSnap = new java.util.LinkedHashMap<>(
                        ProductionQueue.get().getPinnedRecipes());
                final ItemKey ufcKey = com.gtnhrts.recipe.ItemKeyAdapter.getUniversalFluidCellKey();
                final int targetQty = entry.getCount();
                com.gtnhrts.recipe.InGameRecipeSource src = com.gtnhrts.recipe.InGameRecipeSource.get();
                if (src.isIndexed() && src.hasCachedReachabilityFor(stockSnap, stationsSnap)) {
                    ProductionPlan plan = com.gtnhrts.recipe.ProductionPlanner.plan(
                            entry.target, targetQty, true, stockSnap, stationsSnap, src, pinnedSnap, ufcKey);
                    if (plan != null) {
                        entry.setLastPlan(plan);
                    }
                } else {
                    com.gtnhrts.core.ClientWarmupManager.runWorldAsync("tinkers_plan:" + entry.target.canonicalKey(), new Runnable() {
                        @Override
                        public void run() {
                            try {
                                ProductionPlan plan = com.gtnhrts.recipe.ProductionPlanner.plan(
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
