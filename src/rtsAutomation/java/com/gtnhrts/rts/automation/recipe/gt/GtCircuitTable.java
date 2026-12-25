package com.gtnhrts.rts.automation.recipe.gt;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;

public final class GtCircuitTable {
    private final Map<ItemKey, Integer> byItem;
    private final Map<Integer, ItemKey> byConfig;
    private final boolean available;

    public GtCircuitTable(Map<ItemKey, Integer> itemToConfig) {
        Objects.requireNonNull(itemToConfig, "itemToConfig");
        Map<ItemKey, Integer> items = new LinkedHashMap<>();
        Map<Integer, ItemKey> configs = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> entry : itemToConfig.entrySet()) {
            ItemKey key = Objects.requireNonNull(entry.getKey(), "circuit key");
            Integer config = Objects.requireNonNull(entry.getValue(), "circuit config");
            if (config <= 0) throw new IllegalArgumentException("circuit config must be > 0");
            if (configs.containsKey(config) && !configs.get(config).equals(key)) {
                throw new IllegalArgumentException("duplicate circuit config");
            }
            items.put(key, config);
            configs.putIfAbsent(config, key);
        }
        this.byItem = Collections.unmodifiableMap(items);
        this.byConfig = Collections.unmodifiableMap(configs);
        this.available = true;
    }
    private GtCircuitTable() { this.byItem = Map.of(); this.byConfig = Map.of(); this.available = false; }
    public static GtCircuitTable unavailable() { return new GtCircuitTable(); }
    public static GtCircuitTable ofEntries(Map<ItemKey, Integer> entries) { return new GtCircuitTable(entries); }
    public boolean available() { return available; }
    public OptionalInt configOf(ItemKey key) {
        if (!available || key == null) return OptionalInt.empty();
        Integer value = byItem.get(key);
        return value == null ? OptionalInt.empty() : OptionalInt.of(value);
    }
    public Optional<ItemKey> keyFor(int config) {
        return available ? Optional.ofNullable(byConfig.get(config)) : Optional.empty();
    }
    public Map<ItemKey, Integer> entries() { return byItem; }
}
