package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.StorageDepositAction;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.function.Supplier;

/** 一张订单的防烫暂存记录。开箱时没有可移动物品，换箱也无济于事。 */
final class HotItemOffload {
    private Map<Integer, ItemKey> unmatched = Map.of();

    StorageDepositAction plan(Map<Integer, ItemKey> carried, Set<ItemKey> held,
                              IntPredicate locked, Supplier<BlockPos3> findChest) {
        Map<Integer, ItemKey> slots = new LinkedHashMap<>();
        carried.forEach((slot, key) -> {
            if (locked.test(slot)) return;
            for (ItemKey input : held) {
                if (input.matches(key) || key.matches(input)) return;
            }
            slots.put(slot, key);
        });
        if (slots.equals(unmatched)) return null;
        reset();
        if (slots.isEmpty()) return null;
        BlockPos3 chest = findChest.get();
        return chest == null ? null : new StorageDepositAction(chest, Set.of(), 36).onlyHotSlots(slots);
    }

    void noMatch(Map<Integer, ItemKey> slots) {
        unmatched = Map.copyOf(slots);
    }

    void reset() {
        unmatched = Map.of();
    }
}
