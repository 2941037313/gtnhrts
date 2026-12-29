package com.rtsforeman.legacy.production.execution.actions;

import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** 工作台取成品的落点选择。只读取相邻容器，不从中拿取旧库存。 */
final class CraftResultPickup {
    private CraftResultPickup() {}

    /**
     * 匠魂合成站 Shift 取货会先补相邻容器里的同种堆叠，再把剩余量给玩家。
     * 扩容箱的堆叠上限可能超过物品上限，看到同种堆叠就改用普通点击。
     */
    static boolean mayRefillStorage(List<Slot> storage, ItemStack output) {
        if (storage.isEmpty() || !output.isStackable()) return false;
        for (Slot slot : storage) {
            ItemStack item = slot.getStack();
            if (item != null && item.stackSize > 0 && item.getItem() == output.getItem()
                    && (!output.getHasSubtypes() || item.getItemDamage() == output.getItemDamage())
                    && ItemStack.areItemStackTagsEqual(item, output)) return true;
        }
        return false;
    }

    static int gridItems(List<Slot> grid) {
        int count = 0;
        for (Slot slot : grid) {
            ItemStack input = slot.getStack();
            if (input != null && input.stackSize > 0) count += input.stackSize;
        }
        return count;
    }

    /** 先确认整批放得下，再拿起成品。优先并入已有堆叠，允许一批分到多个格子。 */
    static List<Slot> destinations(List<Slot> playerSlots, ItemStack output) {
        int remaining = output.stackSize;
        List<Slot> targets = new ArrayList<>();
        for (int pass = 0; pass < 2; pass++) {
            for (Slot slot : playerSlots) {
                ItemStack current = slot.getStack();
                boolean empty = current == null || current.stackSize <= 0;
                boolean useEmptySlots = pass == 1;
                if (empty != useEmptySlots || !slot.isItemValid(output)) continue;
                if (!empty && (!current.isItemEqual(output) || !ItemStack.areItemStackTagsEqual(current, output))) continue;
                int space = Math.min(slot.getSlotStackLimit(), output.getMaxStackSize())
                        - (empty ? 0 : current.stackSize);
                if (space <= 0) continue;
                targets.add(slot);
                remaining -= space;
                if (remaining <= 0) return targets;
            }
        }
        return List.of();
    }
}
