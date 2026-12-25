package com.gtnhrts.rts.archcore.projection;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;

/** Confirmed read-only stock only; unknown stock ignores all numeric amounts. */
public record ProjectionStock(Map<ItemKey, Integer> confirmedAvailable, boolean known, long observedAtTick) {
    public ProjectionStock {
        Objects.requireNonNull(confirmedAvailable, "confirmedAvailable");
        TreeMap<ItemKey, Integer> sorted = new TreeMap<>(ProjectionRules.ITEM_ORDER);
        for (Map.Entry<ItemKey, Integer> entry : confirmedAvailable.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() < 0)
                throw new IllegalArgumentException("invalid stock amount");
            sorted.put(entry.getKey(), entry.getValue());
        }
        confirmedAvailable = Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
        if (observedAtTick < 0) throw new IllegalArgumentException("observedAtTick must be >= 0");
    }
    public static ProjectionStock unknown() { return new ProjectionStock(Map.of(), false, 0L); }
    public int available(ItemKey key) {
        if (!known || key == null) return 0;
        return confirmedAvailable.getOrDefault(key, 0);
    }
}
