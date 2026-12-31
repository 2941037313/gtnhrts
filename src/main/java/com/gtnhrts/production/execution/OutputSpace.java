package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.WorkshopObservations.Bay;
import com.gtnhrts.world.WorkshopObservations.PortSize;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Estimates only when to visit. Neither the previous capacity nor a visible stack is a receipt. */
record OutputSpace(int batches, int freeBatches, boolean measured) {
    static final OutputSpace UNKNOWN = new OutputSpace(Integer.MAX_VALUE, Integer.MAX_VALUE, false);

    static OutputSpace estimate(RecipeStep recipe, int per, List<Bay> bays) {
        if (bays.isEmpty()) return UNKNOWN;
        var items = new LinkedHashMap<ItemKey, Integer>();
        var fluids = new LinkedHashMap<ItemKey, Integer>();
        var main = recipe.primaryOutput;
        (main.isFluid() ? fluids : items).put(main, per);
        for (var extra : recipe.extraOutputs) {
            if (extra.item == null || extra.count <= 0 || extra.item.equals(main)) continue;
            (extra.item.isFluid() ? fluids : items).merge(extra.item, extra.count, StageSupplies::add);
        }
        int limit = Integer.MAX_VALUE, free = Integer.MAX_VALUE;
        boolean known = false;
        if (!items.isEmpty()) {
            var stacks = new LinkedHashMap<ItemKey, Integer>();
            items.keySet().forEach(key -> stacks.put(key, ProductionPlanner.estimateMaxStackSize(key)));
            // Independent outlets can fill separately. Do not multiply the common bus by the furnace count.
            for (var bay : bays) {
                if (bay.fluid() || bay.size().slots() <= 0) continue;
                int capacity = fit(bay, items, stacks, false);
                if (capacity <= 0) continue;
                known = true;
                limit = Math.min(limit, capacity);
                if (bay.stock() != null && !bay.stock().entries().isEmpty())
                    free = Math.min(free, fit(bay, items, stacks, true));
            }
            if (!known) for (var e : items.entrySet())
                limit = Math.min(limit, Math.max(1, stacks.get(e.getKey()) / e.getValue()));
        }
        for (var e : fluids.entrySet()) {
            int capacity = Integer.MAX_VALUE;
            for (var bay : bays) {
                if (!bay.fluid()) continue;
                var contents = bay.stock();
                if (contents == null || contents.entries().isEmpty()) {
                    if (fluids.size() == 1 && bay.size().tankMb() > 0)
                        capacity = Math.min(capacity, bay.size().tankMb());
                    continue;
                }
                for (var value : contents.entries()) {
                    if (!e.getKey().equals(value.key())) continue;
                    int mb = value.capacity() != null ? value.capacity() : bay.size().tankMb();
                    if (mb <= 0 || mb < value.amount()) continue;
                    capacity = Math.min(capacity, mb);
                    free = Math.min(free, (mb - value.amount()) / e.getValue());
                }
            }
            if (capacity == Integer.MAX_VALUE) capacity = 16000;
            else known = true;
            limit = Math.min(limit, Math.max(1, capacity / e.getValue()));
        }
        return known ? new OutputSpace(limit, free, true) : UNKNOWN;
    }

    private static int stack(PortSize size, int normal) {
        int limit = size.slotLimit() > 0 ? Math.min(size.slotLimit(), normal) : normal;
        // A large count in one stack does not establish that all other slots accept it.
        return size.slots() == 1 ? Math.max(limit, size.largestStack()) : limit;
    }

    /** Each distinct product needs its own stack, including the last partly filled stack. */
    private static int fit(Bay bay, Map<ItemKey, Integer> items, Map<ItemKey, Integer> stacks, boolean occupied) {
        var size = bay.size();
        int slots = size.slots();
        var spare = new LinkedHashMap<ItemKey, Long>();
        if (occupied) for (var value : bay.stock().entries()) {
            slots--;
            Integer normal = stacks.get(value.key());
            if (normal != null) spare.merge(value.key(),
                    Math.max(0L, (long) stack(size, normal) - value.amount()), Long::sum);
        }
        int low = 0, high = Integer.MAX_VALUE;
        for (var e : items.entrySet()) {
            long room = spare.getOrDefault(e.getKey(), 0L)
                    + (long) Math.max(0, slots) * stack(size, stacks.get(e.getKey()));
            high = (int) Math.min(high, room / e.getValue());
        }
        while (low < high) {
            int n = low + (int) ((high - (long) low + 1) / 2);
            long used = 0;
            for (var e : items.entrySet()) {
                long need = (long) n * e.getValue() - spare.getOrDefault(e.getKey(), 0L);
                if (need > 0) used += 1 + (need - 1) / stack(size, stacks.get(e.getKey()));
            }
            if (used <= slots) low = n;
            else high = n - 1;
        }
        return low;
    }
}
