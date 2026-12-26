package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.features.thaumcraft.Tc4AspectMaterials.Material;
import com.gtnhrts.production.recipe.ItemKey;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/** 同一物品只解析一次要素，分别按每种要素的单件产量排序。只接收调用方有权读取的库存。 */
final class AspectInventoryIndex {
    record Source(ItemKey key, Map<String, Integer> aspects, boolean eligible) {
        Source {
            aspects = Map.copyOf(aspects);
        }
    }

    private static final Comparator<Material> ORDER = Comparator.comparingInt(Material::amount).reversed()
            .thenComparing(Comparator.comparingInt(Material::stock).reversed())
            .thenComparing(m -> m.key().canonicalKey());

    private final Map<ItemKey, Source> known = new HashMap<>();
    private final ArrayDeque<ItemKey> pending = new ArrayDeque<>();
    private final Map<String, NavigableSet<Material>> byTag = new HashMap<>();
    private final Map<String, List<Material>> published = new HashMap<>();
    private final Set<String> dirty = new HashSet<>();
    private Map<ItemKey, Integer> counts = Map.of();
    private Map<ItemKey, Set<String>> checked = Map.of();

    boolean replace(Map<ItemKey, Integer> available, Map<String, Set<ItemKey>> selected) {
        return replace(available, selected, Map.of());
    }

    boolean replace(Map<ItemKey, Integer> available, Map<String, Set<ItemKey>> selected, Map<ItemKey, Integer> unsafe) {
        Map<ItemKey, Integer> next = new LinkedHashMap<>();
        // 优先解析已勾选的物品。即使仓库没有了，玩家仍然能取消。
        Map<ItemKey, Set<String>> nextChecked = new HashMap<>();
        selected.forEach((tag, keys) -> keys.forEach(key -> {
            next.put(key, 0);
            nextChecked.computeIfAbsent(key, ignored -> new HashSet<>()).add(tag);
        }));
        available.forEach((key, amount) -> {
            if (!AspectSelectionStore.concrete(key) || amount == null || amount <= 0) return;
            int safe = amount - unsafe.getOrDefault(key, 0);
            if (safe > 0) next.put(key, safe);
        });
        if (next.equals(counts) && nextChecked.equals(checked)) return false;
        // 库存数字变化时仅更新受影响的物品。大型 ME 网络中每批新物品都重排整张表会引起卡顿。
        Set<ItemKey> changed = new HashSet<>();
        counts.forEach((key, count) -> {
            if (!count.equals(next.get(key)) || !Objects.equals(checked.get(key), nextChecked.get(key))) changed.add(key);
        });
        for (ItemKey key : nextChecked.keySet()) if (!counts.containsKey(key)) changed.add(key);
        for (ItemKey key : changed) if (counts.containsKey(key)) updateRows(key, false);
        known.keySet().retainAll(next.keySet());
        pending.clear();
        for (ItemKey key : next.keySet()) if (!known.containsKey(key)) pending.add(key);
        counts = next;
        checked = nextChecked;
        for (ItemKey key : changed) if (counts.containsKey(key)) updateRows(key, true);
        return true;
    }

    void advance(Function<ItemKey, Source> lookup, int limit, long nanos) {
        long start = System.nanoTime();
        for (int i = 0; i < limit && !pending.isEmpty(); i++) {
            ItemKey key = pending.removeFirst();
            if (checked.containsKey(key)) updateRows(key, false);
            known.put(key, lookup.apply(key));
            updateRows(key, true);
            if (System.nanoTime() - start >= nanos) break;
        }
    }

    boolean loading() { return !pending.isEmpty(); }
    int scanned() { return known.size(); }
    int total() { return counts.size(); }

    private void updateRows(ItemKey key, boolean add) {
        Source source = known.get(key);
        int stock = counts.get(key);
        Set<String> selected = checked.getOrDefault(key, Set.of());
        Map<String, Integer> aspects = source == null ? Map.of() : source.aspects;
        aspects.forEach((tag, amount) -> {
            boolean enabled = selected.contains(tag);
            if (amount <= 0 || stock <= 0 && !enabled) return;
            update(tag, new Material(source.key, stock, amount, aspects, enabled, source.eligible), add);
        });
        for (String tag : selected) {
            // 尚未解析，或附属模组已移除，仍须允许撤销原授权。
            if (aspects.getOrDefault(tag, 0) <= 0) {
                update(tag, new Material(key, stock, 0, aspects, true, false), add);
            }
        }
    }

    private void update(String tag, Material material, boolean add) {
        var entries = byTag.computeIfAbsent(tag, ignored -> new TreeSet<>(ORDER));
        if (add) entries.add(material);
        else entries.remove(material);
        dirty.add(tag);
    }

    Map<String, List<Material>> rows() {
        for (String tag : dirty) {
            var entries = byTag.get(tag);
            if (entries.isEmpty()) published.remove(tag);
            else published.put(tag, List.copyOf(entries));
        }
        dirty.clear();
        return Map.copyOf(published);
    }
}
