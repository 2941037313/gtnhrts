package com.gtnhrts.production.execution.gui;

import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** Only used to decide whether a resynchronized click already took effect. Never replays clicks. */
public final class ClickPrediction {
    private final InventoryPlayer player;
    private final Container window;
    private final ItemStack cursor;
    private final int first;
    private final List<ItemStack> before;

    ClickPrediction(InventoryPlayer player, Container window, int slot, int mode) {
        this.player = player;
        this.window = window;
        cursor = ItemStack.copyItemStack(player.getItemStack());
        boolean pickup = mode == GuiClickDriver.MODE_PICKUP;
        first = pickup ? slot : 0;
        int size = pickup ? 1 : window.inventorySlots.size();
        before = new ArrayList<>(size);
        for (int i = 0; i < size; i++) before.add(ItemStack.copyItemStack(window.getSlot(first + i).getStack()));
    }

    void record(ClickReceipts receipts) {
        record(receipts, player, window, first, before, cursor);
    }

    public static void recordOverlay(InventoryPlayer player, Container window, List<ItemStack> before) {
        record(ClickReceipts.live(), player, window, 0, before, null);
    }

    private static void record(ClickReceipts receipts, InventoryPlayer player, Container window,
                               int first, List<ItemStack> before, ItemStack cursor) {
        for (int i = 0; i < before.size(); i++) {
            int index = first + i;
            Slot slot = window.getSlot(index);
            ItemStack current = slot.getStack();
            boolean changed = !same(before.get(i), current);
            if (!changed && before.size() > 1) continue;
            ItemStack after = ItemStack.copyItemStack(current);
            receipts.expect(index, () -> window.getSlot(index) == slot && same(after, slot.getStack()), changed);
        }
        ItemStack after = ItemStack.copyItemStack(player.getItemStack());
        receipts.expect(-1, () -> same(after, player.getItemStack()), !same(cursor, after));
    }

    // IC2 and other renderers can attach an empty tag to an otherwise untagged stack.
    // Never ignore actual metadata, fluid contents, charge, tool state or named tags.
    static boolean same(ItemStack a, ItemStack b) {
        return ItemStack.areItemStacksEqual(a, b) || (a != null && b != null && a.stackSize == b.stackSize
                && a.isItemEqual(b) && (!a.hasTagCompound() || a.getTagCompound().hasNoTags())
                && (!b.hasTagCompound() || b.getTagCompound().hasNoTags()));
    }
}
