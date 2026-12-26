package com.gtnhrts.features.botania;

import com.gtnhrts.compat.botania.BotaniaBridge.Kind;
import com.gtnhrts.compat.botania.BotaniaBridge.RecipeInfo;
import com.gtnhrts.production.recipe.ItemKey;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One round at a time. Only the actual stock projection, never the ore dictionary, supplies quantities. */
final class BotaniaPlan {
    private BotaniaPlan() {}

    record Selection(List<ItemKey> items, ItemKey missing) {
        boolean complete() { return missing == null; }

        Map<ItemKey, Integer> deficits(Map<ItemKey, Integer> carried) {
            Map<ItemKey, Integer> needed = new LinkedHashMap<>();
            for (var item : items) needed.merge(item, 1, Integer::sum);
            needed.replaceAll((item, count) -> count - carried.getOrDefault(item, 0));
            needed.values().removeIf(count -> count <= 0);
            return needed;
        }
    }

    static List<List<ItemKey>> needs(RecipeInfo recipe, boolean water, int sites) {
        var needs = new ArrayList<List<ItemKey>>();
        if (recipe.kind == Kind.PURE_DAISY) {
            return Collections.nCopies(sites, recipe.choices.get(0));
        }
        needs.addAll(recipe.choices);
        if (recipe.kind == Kind.APOTHECARY) {
            needs.add(List.of(recipe.seed));
            if (!water) needs.add(List.of(recipe.waterBucket));
        } else if (recipe.kind == Kind.RUNIC_ALTAR) {
            needs.add(List.of(recipe.livingrock));
            needs.add(List.of(recipe.wand));
        }
        return needs;
    }

    /** Bipartite matching allows a broad earlier ore slot to give up the sole exact item to a later slot. */
    static Selection select(List<List<ItemKey>> needs, Map<ItemKey, Integer> stock, Map<ItemKey, Integer> carried) {
        // Index once. A single logWood ingredient can have hundreds of alternatives in GTNH.
        Map<String, List<ItemKey>> byId = new LinkedHashMap<>();
        stock.forEach((key, count) -> {
            if (count > 0) byId.computeIfAbsent(key.registryId, ignored -> new ArrayList<>()).add(key);
        });
        var options = new ArrayList<List<ItemKey>>();
        for (var slot : needs) {
            Set<ItemKey> matching = new LinkedHashSet<>();
            for (var pattern : slot) {
                for (var item : byId.getOrDefault(pattern.registryId, List.of())) {
                    if (item.matches(pattern)) matching.add(item);
                }
            }
            List<ItemKey> candidates = new ArrayList<>(matching);
            candidates.sort(Comparator.<ItemKey>comparingInt(k -> carried.getOrDefault(k, 0)).reversed()
                    .thenComparing(ItemKey::canonicalKey));
            options.add(candidates);
        }
        ItemKey[] result = new ItemKey[needs.size()];
        // Maximize what is already in hand before opening storage for the other ingredients.
        if (stock != carried && !carried.isEmpty()) {
            var local = new LinkedHashMap<ItemKey, Integer>();
            carried.forEach((key, count) -> local.put(key, Math.min(count, stock.getOrDefault(key, 0))));
            for (int i = 0; i < result.length; i++) assign(i, options, local, result, new LinkedHashSet<>());
        }
        for (int i = 0; i < result.length; i++) {
            if (result[i] != null) continue;
            if (!assign(i, options, stock, result, new LinkedHashSet<>())) {
                return new Selection(List.of(), needs.get(i).get(0));
            }
        }
        return new Selection(List.copyOf(Arrays.asList(result)), null);
    }

    private static boolean assign(int slot, List<List<ItemKey>> options, Map<ItemKey, Integer> stock,
                                  ItemKey[] result, Set<ItemKey> seen) {
        for (ItemKey candidate : options.get(slot)) {
            if (!seen.add(candidate)) continue;
            int used = 0;
            for (ItemKey assigned : result) if (candidate.equals(assigned)) used++;
            if (used < stock.getOrDefault(candidate, 0)) {
                result[slot] = candidate;
                return true;
            }
            for (int i = 0; i < result.length; i++) {
                if (candidate.equals(result[i]) && assign(i, options, stock, result, seen)) {
                    result[slot] = candidate;
                    return true;
                }
            }
        }
        return false;
    }

    static int netOutput(ItemKey output, int perCraft, List<ItemKey> consumed) {
        int result = perCraft;
        for (var input : consumed) if (input.equals(output)) result--;
        return result;
    }

    /** A returned input, a pre-existing stack or a larger unrelated pickup cannot advance multiple rounds. */
    static int confirmedGain(int before, int now, int expected, boolean stationFinished, boolean returnsCollected) {
        if (!stationFinished || !returnsCollected || expected < 1 || (long) now - before < expected) return 0;
        return expected;
    }
}
