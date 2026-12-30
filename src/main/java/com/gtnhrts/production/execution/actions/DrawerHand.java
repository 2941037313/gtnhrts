package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

/** Only a confirmed mode-2 swap authorizes the following bare-hand click. */
final class DrawerHand {
    private final Object player, link, world;
    private final int main, hotbar;
    private final ItemStack parked;
    private ClickReceipts.Confirmation swap;
    private ItemStack collected;
    private boolean restoring;

    static int spare(ItemStack[] slots, int selected, ItemStack target) {
        int candidate = -1, ordinary = -1;
        for (int i = 0; i < 9; i++) {
            var stack = slots[i];
            if (stack == null || i == selected || ClickPrediction.sameKind(stack, target)) continue;
            if (stack.getMaxStackSize() > 1) {
                if (!TaskManager.isReservedProductionHotbarSlot(i)) return i;
                // 九格原本都放了东西时，仍可临时借一格，用完按原位置换回。
                if (ordinary < 0) ordinary = i;
            }
            if (candidate < 0) candidate = i;
        }
        return ordinary >= 0 ? ordinary : candidate;
    }

    static DrawerHand borrow(Minecraft mc, ItemStack target) {
        var bag = mc.thePlayer.inventory;
        int hotbar = spare(bag.mainInventory, bag.currentItem, target);
        if (hotbar < 0 || !ClickReceipts.dispatching() || ClickReceipts.live().unsettled()
                || HeadlessContainerHelper.shouldYieldContainerActions(mc)) return null;
        for (int main = 9; main < 36; main++) {
            if (bag.mainInventory[main] == null && !TaskManager.isReservedProductionHotbarSlot(main))
                return new DrawerHand(mc, main, hotbar);
        }
        return null;
    }

    private DrawerHand(Minecraft mc, int main, int hotbar) {
        player = mc.thePlayer;
        world = mc.theWorld;
        link = mc.getNetHandler();
        this.main = main;
        this.hotbar = hotbar;
        parked = mc.thePlayer.inventory.mainInventory[hotbar].copy();
        exchange(mc);
        // Also protect the parked stack from ordinary production offloads and late cancellation.
        com.gtnhrts.interaction.InteractionHost.current().onHotbarSwap(main, hotbar, parked);
    }

    private void exchange(Minecraft mc) {
        int slot = HeadlessContainerHelper.findPlayerInventoryContainerSlot(mc, main);
        var window = mc.thePlayer.inventoryContainer;
        if (slot < 0 || window == null || slot >= window.inventorySlots.size()
                || window.getSlot(slot).inventory != mc.thePlayer.inventory
                || window.getSlot(slot).getSlotIndex() != main) throw changed();
        HeadlessContainerHelper.playerInventoryWindowClick(mc, slot, hotbar, 2);
        swap = ClickReceipts.live().confirmation(mc.thePlayer.inventoryContainer);
        if (swap == null) throw changed();
    }

    private static ClickReceipts.Hold changed() {
        return new ClickReceipts.Hold("抽屉借位的背包格、快捷栏或交换回执已变化，请核对原物");
    }

    boolean empty(Minecraft mc) {
        return !restoring && mc.thePlayer == player && mc.thePlayer.inventory.mainInventory[hotbar] == null;
    }

    boolean ready(Minecraft mc, boolean release) {
        if (ClickReceipts.live().unsettled()) return false;
        if (player != mc.thePlayer || world != mc.theWorld || link == null || link != mc.getNetHandler() || !swap.accepted())
            throw changed();
        if (mc.thePlayer.ridingEntity != null || mc.thePlayer.inventory.currentItem == hotbar
                || mc.thePlayer.inventory.getItemStack() != null || mc.thePlayer.isUsingItem()
                || HeadlessContainerHelper.shouldYieldContainerActions(mc)
                || HeadlessContainerHelper.isServerContainerOpen(mc)) return false;
        var slots = mc.thePlayer.inventory.mainInventory;
        if (restoring) {
            if (!ClickPrediction.same(parked, slots[hotbar]) || !ClickPrediction.same(collected, slots[main]))
                throw changed();
            return true;
        }
        if (!ClickPrediction.same(parked, slots[main])) throw changed();
        if (!release) {
            if (slots[hotbar] != null) throw changed();
            return true;
        }
        collected = ItemStack.copyItemStack(slots[hotbar]);
        restoring = true;
        exchange(mc);
        return false;
    }
}
