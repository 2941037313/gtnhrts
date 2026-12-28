package com.gtnhrts.rts.automation.tinkers;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Read-only available stock (already net of other reservations when supplied by the host). */
public record TinkersStock(Map<ItemKey, Integer> items, Map<FluidKey, Integer> fluids) {
    public TinkersStock {
        items = copyItems(items);
        fluids = copyFluids(fluids);
    }

    public static TinkersStock empty() {
        return new TinkersStock(Map.of(), Map.of());
    }

    public int items(ItemKey key) {
        Integer count = items.get(key);
        return count == null ? 0 : count;
    }

    public int fluids(FluidKey key) {
        Integer count = fluids.get(key);
        return count == null ? 0 : count;
    }

    private static Map<ItemKey, Integer> copyItems(Map<ItemKey, Integer> source) {
        Map<ItemKey, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> entry : source.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() < 0) {
                throw new IllegalArgumentException("stock entries must be non-null and non-negative");
            }
            if (entry.getValue() > 0) copy.put(entry.getKey(), entry.getValue());
        }
        return Collections.unmodifiableMap(copy);
    }

    private static Map<FluidKey, Integer> copyFluids(Map<FluidKey, Integer> source) {
        Map<FluidKey, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<FluidKey, Integer> entry : source.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() < 0) {
                throw new IllegalArgumentException("stock entries must be non-null and non-negative");
            }
            if (entry.getValue() > 0) copy.put(entry.getKey(), entry.getValue());
        }
        return Collections.unmodifiableMap(copy);
    }
}
