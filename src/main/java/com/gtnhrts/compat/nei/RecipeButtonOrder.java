package com.gtnhrts.compat.nei;

import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.item.ItemStack;

/** The card has already been resolved. Dispatch the user's action without reopening NEI. */
final class RecipeButtonOrder {
    private RecipeButtonOrder() {}

    static void showTree(ItemKey key, ItemStack stack, String pin) {
        var draft = new ProductionQueue.QueueEntry(key, stack, key.isFluid() || key.isSmelteryFluid() ? 1000 : 1, pin);
        RtsRecipeButton.openRtsRecipeTreeScreen(Minecraft.getMinecraft()).openPatternTree(draft);
    }

    private static void showQueue() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) return;
        var current = mc.currentScreen instanceof codechicken.nei.recipe.GuiRecipe<?> gui
                ? gui.getFirstScreen() : mc.currentScreen;
        var screen = current instanceof LiquidCommanderScreen existing ? existing
                : new LiquidCommanderScreen(LiquidCommanderScreen.Route.HOME);
        if (mc.currentScreen != screen) mc.displayGuiScreen(screen);
        screen.openCraftingSubTab("queue");
        screen.onQueueMutatedFromNei();
    }

    static void submitCard(ItemKey key, ItemStack stack, String pin, boolean fromHotkey, boolean shift, boolean ctrl) {
        int count = quickCount(key, stack, shift, ctrl);
        if (fromHotkey && count > 0) {
            quickCraft(key, stack, count, pin);
        } else if (shift) {
            // 与预览中的「加入队列」一致。每次点击保留这张配方，空队列和暂停队列都不自动开始。
            var draft = new ProductionQueue.QueueEntry(key, stack, count, pin);
            boolean added = RtsUiApi.crafting().enqueueOnly(draft, false);
            if (added) showQueue();
            String amount = key.isFluid() || key.isSmelteryFluid() ? " " + count + " L" : " ×" + count;
            MuoniumIslandBridge.publishNotice(added ? RtsI18n.zhEn("已加入队列", "Queued")
                    : RtsI18n.zhEn("加入队列失败", "Could not queue"), key.displayName + amount, added ? "ok" : "warn");
        } else {
            StandaloneQuantityPickerOverlay.get().open(key, stack, pin, count);
        }
    }

    static int quickCount(ItemKey key, ItemStack stack) {
        return quickCount(key, stack, GuiScreen.isShiftKeyDown(), GuiScreen.isCtrlKeyDown());
    }

    private static int quickCount(ItemKey key, ItemStack stack, boolean shift, boolean ctrl) {
        return RtsRecipeButtonHandler.ButtonPolicy.quickCraftCount(shift, ctrl,
                stack != null ? stack.getMaxStackSize() : 64, key.isFluid() || key.isSmelteryFluid());
    }

    /** Report the outcome of an explicit quick-craft hotkey, including rejected requests. */
    static String quickCraft(ItemKey key, ItemStack outStack, int quickCount, String pin) {
        var tasks = TaskManager.get();
        boolean busy = tasks.willAppendOrder();
        boolean ok = tasks.enqueueOrStart(key, outStack, quickCount, pin);
        String status = !ok ? RtsI18n.zhEn("无法合成", "Could not start")
                : busy ? RtsI18n.zhEn("已加入队列", "Queued") : RtsI18n.zhEn("已开始合成", "Crafting");
        String name = outStack != null ? outStack.getDisplayName() : key.displayName;
        String quantity = key.isFluid() || key.isSmelteryFluid() ? " " + quickCount + " L" : " ×" + quickCount;
        String detail = ok ? name + quantity : tasks.getLastNotice();
        MuoniumIslandBridge.publishNotice(status, detail, ok ? "ok" : "warn");
        return detail == null || detail.isBlank() ? status : status + " · " + detail;
    }
}
