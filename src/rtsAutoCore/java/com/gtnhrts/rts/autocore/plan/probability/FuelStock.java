package com.gtnhrts.rts.autocore.plan.probability;

import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.*;

/** Confirmed fuel units by canonical key and confirmed residual burn ticks only. */
public record FuelStock(Map<ResourceKey, Integer> availableUnits, int confirmedResidualBurnTicks) {
    public FuelStock {
        if (availableUnits == null)
            throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": availableUnits required");
        LinkedHashMap<ResourceKey, Integer> sorted = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, Integer> e : sortedEntries(availableUnits).entrySet()) sorted.put(e.getKey(), e.getValue());
        availableUnits = Collections.unmodifiableMap(sorted);
        if (confirmedResidualBurnTicks < 0)
            throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": residual ticks must be >= 0");
    }
    public static FuelStock empty() { return new FuelStock(Map.of(), 0); }
    public int availableFor(ResourceKey key) {
        return key == null ? 0 : availableUnits.getOrDefault(key, 0);
    }
    static TreeMap<ResourceKey, Integer> sortedEntries(Map<ResourceKey, Integer> source) {
        TreeMap<ResourceKey, Integer> sorted = new TreeMap<>(Comparator.comparing(ResourceKey::canonical));
        for (Map.Entry<ResourceKey, Integer> e : source.entrySet()) {
            ResourceKey key = e.getKey();
            Integer amount = e.getValue();
            if (key == null || amount == null || amount < 0)
                throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": invalid confirmed fuel amount");
            sorted.merge(key, amount, (a, b) -> {
                long sum = (long) a + b;
                if (sum > Integer.MAX_VALUE)
                    throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": fuel amount overflow");
                return (int) sum;
            });
        }
        return sorted;
    }
}
