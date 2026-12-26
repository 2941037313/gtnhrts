package com.gtnhrts.rts.archcore.build.plan;

import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.List;
import java.util.Objects;

/** One missing item key and its exact production goal; never a partial or speculative amount. */
public record ProductionNeed(ItemKey key, int amount, Goal goal, List<Integer> stageIndexes) {
    public ProductionNeed {
        Objects.requireNonNull(key, "key");
        if (amount <= 0) throw new IllegalArgumentException("amount must be > 0");
        Objects.requireNonNull(goal, "goal");
        if (!goal.key().equals(key) || goal.amount() != amount)
            throw new IllegalArgumentException("goal must match key and amount");
        Objects.requireNonNull(stageIndexes, "stageIndexes");
        stageIndexes = List.copyOf(new java.util.TreeSet<>(stageIndexes));
        for (Integer index : stageIndexes)
            if (index == null || index < 0) throw new IllegalArgumentException("invalid stage index");
    }
}
