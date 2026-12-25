package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Plan a whole empty matrix before touching the cursor. Each source is picked up once. */
record CraftGridFill(int batches, Map<Slot, List<Slot>> moves) {
    private record Source(Slot slot, ItemKey key, int count) {}

    static CraftGridFill plan(ContainerSlotAdapter slots, IngredientSpec[] pattern, int limit) {
        if (limit <= 0 || slots.craftGridSlots.size() != pattern.length) return null;
        var order = new ArrayList<Integer>();
        for (int i = 0; i < pattern.length; i++) {
            var slot = slots.craftGridSlots.get(i);
            if (slot.getHasStack()) return null;
            var spec = pattern[i];
            if (spec == null) continue;
            if (spec.nonConsumed || spec.isProgrammedCircuit || spec.count != 1) return null;
            limit = Math.min(limit, slot.getSlotStackLimit());
            order.add(i);
        }
        if (order.isEmpty()) return null;
        order.sort(Comparator.comparingInt(i -> pattern[i].allocationPriority()));
        var sources = new ArrayList<Source>();
        for (Slot slot : slots.playerSlots) {
            ItemStack stack = slot.getStack();
            if (stack == null || !stack.isStackable() || stack.isItemStackDamageable() || stack.hasTagCompound()
                    || stack.stackSize <= 0 || stack.stackSize > stack.getMaxStackSize()
                    || stack.getItem().hasContainerItem(stack)) continue;
            var key = ItemKeyAdapter.fromStack(stack);
            if (key != null) sources.add(new Source(slot, key, stack.stackSize));
        }

        // A pile of 8 × 64 blocks can fill all eight cells with a stack apiece. Do not split
        // the first stack across every cell while seven more full stacks are available.
        int[] left = new int[sources.size()];
        int[] chosen = new int[pattern.length];
        boolean[][] accepts = new boolean[pattern.length][sources.size()];
        for (int i : order) {
            int max = 0;
            for (int s = 0; s < sources.size(); s++) {
                var source = sources.get(s);
                if (pattern[i].accepts(source.key) && slots.craftGridSlots.get(i).isItemValid(source.slot.getStack())) {
                    accepts[i][s] = true;
                    max = Math.max(max, source.count);
                }
            }
            limit = Math.min(limit, max);
        }
        for (int size = limit; size > 0; size--) {
            for (int s = 0; s < sources.size(); s++) left[s] = sources.get(s).count;
            boolean complete = true;
            for (int i : order) {
                int best = -1;
                for (int s = 0; s < sources.size(); s++) {
                    if (!accepts[i][s] || left[s] < size) continue;
                    if (left[s] < sources.get(s).count) { best = s; break; }
                    if (best < 0 || left[s] % size < left[best] % size
                            || left[s] % size == left[best] % size && left[s] > left[best]) best = s;
                }
                if (best < 0) { complete = false; break; }
                chosen[i] = best;
                left[best] -= size;
            }
            if (!complete) continue;
            var moves = new LinkedHashMap<Slot, List<Slot>>();
            for (int i : order) moves.computeIfAbsent(sources.get(chosen[i]).slot, ignored -> new ArrayList<>())
                    .add(slots.craftGridSlots.get(i));
            return new CraftGridFill(size, moves);
        }
        return null;
    }
}
