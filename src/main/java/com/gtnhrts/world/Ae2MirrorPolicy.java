package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * Keep physical access points and logical quantities separate. Neither the visible item list
 * nor its similarity to another list proves grid identity. A live grid is compared by reference.
 */
final class Ae2MirrorPolicy {
    private Ae2MirrorPolicy() {}

    record View(BlockPos3 pos, Object grid, long sampled, Map<ItemKey, Integer> items) {}

    private static boolean excluded(BlockPos3 pos, ItemKey item, Map<ItemKey, Set<BlockPos3>> exhausted) {
        if (exhausted.isEmpty()) return false;
        for (var entry : exhausted.entrySet()) {
            if (entry.getValue().contains(pos) && item.matches(entry.getKey())) return true;
        }
        return false;
    }

    /** Inputs are already filtered for world, access and loaded cache. Never mutate a source map. */
    static Map<BlockPos3, Map<ItemKey, Integer>> select(List<View> observations,
            Map<ItemKey, Set<BlockPos3>> exhausted, BiPredicate<BlockPos3, ItemKey> allowed) {
        if (observations.isEmpty()) return Map.of();
        var result = new LinkedHashMap<BlockPos3, Map<ItemKey, Integer>>();
        var recent = new ArrayList<>(observations);
        recent.sort(Comparator.comparingLong(View::sampled).reversed()
                .thenComparing(v -> !WorldStation.AE2_WIRELESS_POS.equals(v.pos)));
        var byGrid = new IdentityHashMap<Object, List<View>>();
        var groups = new ArrayList<List<View>>();
        var unknown = new ArrayList<View>();
        for (View view : recent) {
            if (view.grid == null) unknown.add(view);
            else byGrid.computeIfAbsent(view.grid, key -> {
                List<View> group = new ArrayList<>();
                groups.add(group);
                return group;
            }).add(view);
        }

        Set<ItemKey> counted = new HashSet<>();
        for (var group : groups) {
            // Including an observed empty list. A stale alias must never resurrect depleted stock.
            View newest = group.get(0);
            for (var row : newest.items.entrySet()) {
                ItemKey key = row.getKey();
                if (row.getValue() <= 0 || !allowed.test(newest.pos, key)) continue;
                for (var peer : group) {
                    if (excluded(peer.pos, key, exhausted) || !allowed.test(peer.pos, key)) continue;
                    result.computeIfAbsent(peer.pos, p -> new LinkedHashMap<>()).put(key, row.getValue());
                    counted.add(key);
                    break;
                }
            }
        }

        // Unknown grids are independent *candidates*. Publish one observed quantity per overlapping
        // key, retaining unique rows and alternate endpoints. Never discard a whole network based
        // on matching inventory, or add an unverified copy to a known grid.
        if (!exhausted.isEmpty()) {
            Set<BlockPos3> tried = new HashSet<>();
            exhausted.values().forEach(tried::addAll);
            unknown.sort(Comparator.comparing(v -> tried.contains(v.pos)));
        }
        for (var view : unknown) {
            for (var row : view.items.entrySet()) {
                ItemKey key = row.getKey();
                if (row.getValue() <= 0 || counted.contains(key) || !allowed.test(view.pos, key)
                        || excluded(view.pos, key, exhausted)) continue;
                result.computeIfAbsent(view.pos, p -> new LinkedHashMap<>()).put(key, row.getValue());
                counted.add(key);
            }
        }
        return result;
    }
}
