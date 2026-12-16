package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKey;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/** 每台机器的六面单独记账。覆盖板只能提供物品，不能成为自动卸货的箱子。 */
final class ItemHolderStock {
    private final Map<BlockPos3, Map<Integer, Map<ItemKey, Integer>>> machines = new LinkedHashMap<>();

    void clear() {
        machines.clear();
    }

    boolean update(BlockPos3 pos, Map<Integer, Map<ItemKey, Integer>> bySide) {
        if (bySide.isEmpty()) return machines.remove(pos) != null;
        return !bySide.equals(machines.put(pos, bySide));
    }

    int findSide(BlockPos3 pos, Map<ItemKey, Integer> wanted, Set<Integer> visited) {
        Map<Integer, Map<ItemKey, Integer>> sides = machines.get(pos);
        if (sides == null) return -1;
        for (var side : sides.entrySet()) {
            if (visited.contains(side.getKey())) continue;
            for (var request : wanted.entrySet()) {
                if (request.getValue() <= 0) continue;
                for (ItemKey item : side.getValue().keySet()) {
                    if (item.matches(request.getKey())) return side.getKey();
                }
            }
        }
        return -1;
    }

    void forEach(BiConsumer<BlockPos3, Map<ItemKey, Integer>> visitor) {
        for (var machine : machines.entrySet()) {
            Map<ItemKey, Integer> totals = new LinkedHashMap<>();
            for (Map<ItemKey, Integer> items : machine.getValue().values()) {
                items.forEach((item, count) -> totals.merge(item, count, Integer::sum));
            }
            visitor.accept(machine.getKey(), totals);
        }
    }
}
