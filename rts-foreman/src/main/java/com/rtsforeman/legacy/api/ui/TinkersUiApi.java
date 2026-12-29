package com.rtsforeman.legacy.api.ui;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.compat.tinkers.TinkersRecipeBridge;
import com.rtsforeman.legacy.compat.tinkers.TinkersUpgrade;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ProductionQueue;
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
        return submitDefault(tool, new int[]{headMat, handleMat, accessoryMat, extraMat}, count, false);
    }

    public UiActionResult craftCustomToolNow(TinkersRecipeBridge.ToolSpec tool,
                                             int headMat,
                                             int handleMat,
                                             int accessoryMat,
                                             int extraMat,
                                             int count) {
        return submitDefault(tool, new int[]{headMat, handleMat, accessoryMat, extraMat}, count, true);
    }

    public List<TinkersUpgrade.Choice> candidates(TinkersRecipeBridge.ToolSpec tool) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return List.of();
        return TinkersUpgrade.choices(mc.thePlayer.inventory, tool);
    }

    public TinkersUpgrade.Choice preferred(List<TinkersUpgrade.Choice> choices) {
        if (choices.isEmpty()) return null;
        if (choices.size() == 1 || choices.get(0).slot() == Minecraft.getMinecraft().thePlayer.inventory.currentItem)
            return choices.get(0);
        return null;
    }

    private UiActionResult submitDefault(TinkersRecipeBridge.ToolSpec tool, int[] materials, int count, boolean now) {
        List<TinkersUpgrade.Choice> choices = candidates(tool);
        return submit(tool, materials, count, preferred(choices), false, now);
    }

    /** 点击前再次按原背包格检查。选择失效时绝不能自动改为新造或改用另一把。 */
    public UiActionResult submit(TinkersRecipeBridge.ToolSpec tool, int[] materials, int count,
                                 TinkersUpgrade.Choice original, boolean createNew, boolean now) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return UiActionResult.notInWorld();
        ProductionQueue queue = ProductionQueue.get();
        CraftingUiApi crafting = CraftingUiApi.get();
        int index;
        String notice;
        if (!createNew && original != null) {
            if (!original.stillPresent(mc.thePlayer.inventory))
                return UiActionResult.fail("TOOL_CHANGED", RtsI18n.zhEn("旧工具已改变，请重新选择。", "The tool changed. Select it again."));
            if (count != 1)
                return UiActionResult.fail("SINGLE_TOOL", RtsI18n.zhEn("每次升级一把，批量制作请切换到新造。", "Upgrade one tool at a time. Select New for batches."));
            TinkersUpgrade.Preview preview = TinkersUpgrade.preview(tool, original, materials);
            if (preview.steps().isEmpty()) return UiActionResult.fail("NO_REPLACEMENT", preview.error());
            index = queue.addToolUpgrade(preview.steps(), preview.result());
            if (index < 0) return UiActionResult.fail("ALREADY_QUEUED",
                    RtsI18n.zhEn("这把工具已有升级订单。", "This tool is already queued for upgrade."));
            notice = RtsI18n.zhEn("已加入换件队列 · ", "Queued upgrade · ") + original.tool().getDisplayName();
        } else {
            if (!createNew && !candidates(tool).isEmpty()) return UiActionResult.fail("CHOOSE_TOOL",
                    RtsI18n.zhEn("请手持或选择要升级的工具。", "Hold or select the tool to upgrade."));
            ItemKey key = buildCustomToolKey(tool, materials[0], materials[1], materials[2], materials[3]);
            if (key == null) return UiActionResult.fail("INVALID_TOOL", RtsI18n.zhEn("无法构建匠魂工具配置。", "Invalid tool configuration."));
            int qty = Math.max(1, Math.min(64, count));
            if (now) return crafting.startCraft(key, qty);
            ItemStack icon = buildCustomToolStack(tool, materials[0], materials[1], materials[2], materials[3]);
            var tasks = com.rtsforeman.legacy.production.execution.TaskManager.get();
            if (tasks.isProductionControlActive() || tasks.hasPausedOrSuspendedJob()) {
                return crafting.enqueueOrStart(key, icon, qty, null);
            }
            index = queue.addOrIncrement(key, icon, qty);
            notice = RtsI18n.zhEn("已加入新造队列 · ", "Queued new tool · ") + key.displayName + " ×" + qty;
        }
        if (now) return crafting.startQueueEntry(index);
        // 使用普通队列的库存预留和异步复核，避免单独规划时重复占用前面订单的材料。
        crafting.requestQueuePreview();
        return UiActionResult.ok(notice);
    }
}
