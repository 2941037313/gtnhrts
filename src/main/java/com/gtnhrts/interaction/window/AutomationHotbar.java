package com.gtnhrts.interaction.window;

import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.InteractionHost;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.util.function.IntPredicate;

/** 仅供没有外部窗口的野外操作。借位和归位都固定使用已经检查过的那一格。 */
public final class AutomationHotbar {
    private AutomationHotbar() {}

    public static boolean inventoryWindow(Minecraft mc) {
        var open = mc.thePlayer.openContainer;
        return open == mc.thePlayer.inventoryContainer
                || open != null && open.windowId == 0 && InteractionHost.current().isRtsDummyContainer(open);
    }

    public static boolean ready(Minecraft mc) {
        return mc != null && mc.thePlayer != null && mc.playerController != null
                && inventoryWindow(mc)
                && (mc.currentScreen == null || !InteractionHost.current().isScreenHoldingLocalStack(mc.currentScreen))
                && mc.thePlayer.inventory.getItemStack() == null && !mc.thePlayer.isUsingItem()
                && !HeadlessContainerHelper.shouldYieldContainerActions(mc)
                && !ClickReceipts.live().unsettled() && !InventoryReturnSync.waiting(mc.thePlayer);
    }

    static int choose(int selected, IntPredicate empty, IntPredicate locked) {
        int fallback = -1;
        for (int h = 8; h >= 0; h--) {
            if (locked.test(h)) continue;
            if (empty.test(h)) return h;
            if (h != selected && fallback < 0) fallback = h;
        }
        return fallback;
    }

    public static boolean locked(Minecraft mc, int slot) {
        if (InteractionHost.current().reservedInventorySlot(slot)) return true;
        var player = mc.thePlayer;
        var mapped = player.inventoryContainer.getSlotFromInventory(player.inventory, slot);
        if (mapped == null) return true;
        Boolean previous = HeadlessContainerHelper.setBogoCanTakeStack(true);
        try {
            return !mapped.canTakeStack(player);
        } finally {
            if (Boolean.FALSE.equals(previous)) HeadlessContainerHelper.setBogoCanTakeStack(false);
        }
    }

    public static int destination(Minecraft mc) {
        var inv = mc.thePlayer.inventory;
        return choose(inv.currentItem, i -> inv.mainInventory[i] == null, i -> locked(mc, i));
    }

    public static boolean swap(Minecraft mc, int main, int hotbar) {
        if (!ready(mc) || main < 9 || main >= 36 || hotbar < 0 || hotbar >= 9
                || locked(mc, main) || locked(mc, hotbar)) return false;
        int slot = HeadlessContainerHelper.findPlayerInventoryContainerSlot(mc, main);
        if (slot < 0) return false;
        var items = mc.thePlayer.inventory.mainInventory;
        var source = ItemStack.copyItemStack(items[main]);
        var parked = ItemStack.copyItemStack(items[hotbar]);
        HeadlessContainerHelper.playerInventoryWindowClick(mc, slot, hotbar, 2);
        return ItemStack.areItemStacksEqual(source, items[hotbar]) && ItemStack.areItemStacksEqual(parked, items[main]);
    }
}
