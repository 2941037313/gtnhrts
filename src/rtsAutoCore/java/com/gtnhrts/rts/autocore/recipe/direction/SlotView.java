package com.gtnhrts.rts.autocore.recipe.direction;

import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.*;

public record SlotView(int ingredientIndex, List<ResourceKey> candidates,
        int alternativeCount, int availableTotal) {
    public SlotView {
        if (ingredientIndex < 0) throw new IllegalArgumentException("ingredientIndex must be >= 0");
        if (candidates == null) throw new IllegalArgumentException("candidates must not be null");
        List<ResourceKey> copy = new ArrayList<>();
        for (ResourceKey candidate : candidates) {
            if (candidate == null) throw new IllegalArgumentException("candidate must not be null");
            copy.add(candidate);
        }
        if (copy.isEmpty()) throw new IllegalArgumentException("candidates must not be empty");
        if (alternativeCount != copy.size()) {
            throw new IllegalArgumentException("alternativeCount must equal candidates size");
        }
        if (availableTotal < 0) throw new IllegalArgumentException("availableTotal must be >= 0");
        candidates = List.copyOf(copy);
    }
}
