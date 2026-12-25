package com.gtnhrts.rts.autocore.plan.cost;

import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.*;

/** Immutable normalized cost vector consumed by CostModel; no price/currency/weight field exists. */
public record CostVector(boolean pin, boolean recycle, int tinkersUses, Map<ResourceKey, Long> materialBase,
        long durationTicks, int machineTier, String recipeKey) {
    public CostVector {
        if (tinkersUses < 0 || durationTicks < 0 || machineTier < 0)
            throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": negative cost vector field");
        materialBase = normalizeMaterial(materialBase);
        recipeKey = recipeKey == null ? "" : recipeKey;
    }
    public static CostVector from(RouteCandidate candidate) {
        if (candidate == null) throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": candidate required");
        return new CostVector(candidate.pinned(), candidate.recycle(), candidate.tinkersUses(), candidate.materialBase(),
                candidate.durationTicks(), candidate.machineTier(), candidate.recipeId().canonical());
    }
    /** Canonical sorted material vector: zero entries omitted, negative rejected, no unit conversion. */
    public static Map<ResourceKey, Long> normalizeMaterial(Map<ResourceKey, Long> source) {
        if (source == null) throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": materialBase required");
        TreeMap<ResourceKey, Long> sorted = new TreeMap<>(Comparator.comparing(ResourceKey::canonical));
        for (Map.Entry<ResourceKey, Long> e : source.entrySet()) {
            ResourceKey key = e.getKey();
            Long amount = e.getValue();
            if (key == null || amount == null || amount < 0L)
                throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": invalid material amount");
            if (amount > 0L) sorted.merge(key, amount, (a, b) -> {
                long sum = a + b;
                if (sum < 0L) throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": material overflow");
                return sum;
            });
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }
}
