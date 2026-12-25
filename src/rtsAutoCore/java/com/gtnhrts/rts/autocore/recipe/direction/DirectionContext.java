package com.gtnhrts.rts.autocore.recipe.direction;

import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.*;

public record DirectionContext(ResourceKey targetKey, Goal goal, PlanPolicy policy,
        Map<ResourceKey, Integer> available, Set<ResourceKey> reservedToolKeys) {
    public DirectionContext {
        if (targetKey == null) throw new IllegalArgumentException("targetKey must not be null");
        if (goal == null) throw new IllegalArgumentException("goal must not be null");
        if (policy == null) throw new IllegalArgumentException("policy must not be null");
        if (available == null) throw new IllegalArgumentException("available must not be null");
        if (reservedToolKeys == null) throw new IllegalArgumentException("reservedToolKeys must not be null");
        if (targetKey.canonical() == null || targetKey.canonical().isBlank()) {
            throw new IllegalArgumentException("targetKey canonical required");
        }
        if (!targetKey.equals(goal.key())) {
            throw new IllegalArgumentException("goal.key must equal targetKey");
        }
        LinkedHashMap<ResourceKey, Integer> amounts = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, Integer> entry : available.entrySet()) {
            ResourceKey key = entry.getKey();
            Integer amount = entry.getValue();
            if (key == null) throw new IllegalArgumentException("available key must not be null");
            if (amount == null) throw new IllegalArgumentException("available amount must not be null");
            if (amount < 0) throw new IllegalArgumentException("available amount must be >= 0");
            requireCanonical(key);
            amounts.put(key, amount);
        }
        LinkedHashSet<ResourceKey> reserved = new LinkedHashSet<>();
        for (ResourceKey key : reservedToolKeys) {
            if (key == null) throw new IllegalArgumentException("reservedToolKey must not be null");
            requireCanonical(key);
            reserved.add(key);
        }
        available = Collections.unmodifiableMap(amounts);
        reservedToolKeys = Collections.unmodifiableSet(reserved);
    }
    private static void requireCanonical(ResourceKey key) {
        if (key.canonical() == null || key.canonical().isBlank()) {
            throw new IllegalArgumentException("resource canonical required");
        }
    }
}
