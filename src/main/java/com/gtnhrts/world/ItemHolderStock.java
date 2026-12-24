package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKey;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/** 每台机器的六面单独记账。覆盖板只能提供物品，不能成为自动卸货的箱子。 */
final class ItemHolderStock {
    private final Map<BlockPos3, Map<Integer, Map<ItemKey, Integer>>> machines = new LinkedHashMap<>();

    /** 按站点类型判断。即使覆盖板刚被清空，也不能把机器本体当作储物箱。 */
    static boolean requiresCoverWindow(WorldStation station) {
        return station != null && (station.type == StationType.GT_SINGLEBLOCK || station.type == StationType.GT_MULTIBLOCK);
    }

    void clear() {
        machines.clear();
    }

    boolean update(BlockPos3 pos, Map<Integer, Map<ItemKey, Integer>> bySide) {
        if (bySide.isEmpty()) return machines.remove(pos) != null;
        var previous = machines.put(pos, bySide);
        if (previous == null || !bySide.keySet().equals(previous.keySet())) return true;
        return bySide.entrySet().stream().anyMatch(e -> !ItemKey.sameObservedStock(e.getValue(), previous.get(e.getKey())));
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

    Map<ItemKey, Integer> snapshot(BlockPos3 pos) {
        Map<Integer, Map<ItemKey, Integer>> sides = machines.get(pos);
        if (sides == null) return Map.of();
        Map<ItemKey, Integer> totals = new LinkedHashMap<>();
        for (Map<ItemKey, Integer> items : sides.values()) {
            items.forEach((item, count) -> ItemKey.mergeStock(totals, item, count));
        }
        return totals;
    }

    void forEach(BiConsumer<BlockPos3, Map<ItemKey, Integer>> visitor) {
        for (BlockPos3 pos : machines.keySet()) visitor.accept(pos, snapshot(pos));
    }
}
