package com.gtnhrts.production.recipe;

import net.minecraft.item.ItemStack;

/** One GT item output may occupy several slots of the very same recipe (e.g. 64 + 27 dust). */
public record GtOutputBatch(int first, int amount, int slots) {
    public static GtOutputBatch of(ItemStack[] outputs, int[] chances, int index) {
        ItemStack chosen = outputs[index];
        if (chosen == null || chosen.getItem() == null || chosen.stackSize <= 0)
            return new GtOutputBatch(index, 0, 0);
        if (!guaranteed(chances, index)) return new GtOutputBatch(index, chosen.stackSize, 1);
        int first = index, slots = 1;
        long amount = chosen.stackSize;
        for (int i = 0; i < outputs.length; i++) {
            if (i == index || !sameOutput(chosen, outputs, chances, i)) continue;
            first = Math.min(first, i);
            amount += outputs[i].stackSize;
            slots++;
        }
        // An unrepresentable batch must not turn into a small, apparently valid order.
        return new GtOutputBatch(first, amount > Integer.MAX_VALUE ? 0 : (int) amount, slots);
    }

    boolean includes(ItemStack[] outputs, int[] chances, int index) {
        return index == first || slots > 1 && sameOutput(outputs[first], outputs, chances, index);
    }

    private static boolean sameOutput(ItemStack chosen, ItemStack[] outputs, int[] chances, int index) {
        ItemStack other = outputs[index];
        return other != null && other.stackSize > 0 && guaranteed(chances, index)
                && other.getItem() == chosen.getItem() && other.getItemDamage() == chosen.getItemDamage()
                && ItemStack.areItemStackTagsEqual(other, chosen);
    }

    private static boolean guaranteed(int[] chances, int i) {
        return chances == null || i >= chances.length || chances[i] >= 10000;
    }
}
