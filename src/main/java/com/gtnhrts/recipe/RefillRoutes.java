package com.gtnhrts.recipe;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 记住最近按缺口补料后验证通过的配方选择。配方索引重建时一起清空。
 * 这里只给出重算提示，不保留可执行计划、机器引用或任何虚拟库存。
 */
public final class RefillRoutes {
    private static final int LIMIT = 16;
    private final Map<ItemKey, Hint> hints = new LinkedHashMap<>(LIMIT, 0.75f, true);

    private static final class Hint {
        final int count;
        final Map<String, String> originalPins;
        final Map<String, String> choices;
        final Map<ItemKey, Integer> required;

        Hint(int count, Map<String, String> pins, Map<String, String> choices, Map<ItemKey, Integer> required) {
            this.count = count;
            this.originalPins = new LinkedHashMap<>(pins);
            this.choices = Collections.unmodifiableMap(new LinkedHashMap<>(choices));
            this.required = new LinkedHashMap<>(required);
        }
    }

    synchronized void remember(ItemKey item, int count, Map<String, String> pins,
                               Map<String, String> choices, Map<ItemKey, Integer> required) {
        hints.put(item, new Hint(count, pins, choices, required));
        if (hints.size() > LIMIT) hints.remove(hints.keySet().iterator().next());
    }

    synchronized Map<String, String> lookup(ItemKey item, int count, Map<String, String> pins,
                                            Map<ItemKey, Integer> stock) {
        Hint hint = hints.get(item);
        if (hint == null || count != hint.count || !hint.originalPins.equals(
                pins == null ? Collections.emptyMap() : pins)) return null;
        for (Map.Entry<ItemKey, Integer> input : hint.required.entrySet()) {
            if (stock.getOrDefault(input.getKey(), 0) < input.getValue()) return null;
        }
        return hint.choices;
    }
}
