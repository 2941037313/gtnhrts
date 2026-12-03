package com.gtnhrts.recipe;

import com.gtnhrts.world.WorldStation;

import java.util.List;
import java.util.Map;

/**
 * Abstraction for querying all candidate recipes producing a given {@link ItemKey}.
 */
public interface IRecipeSource {
    List<RecipeStep> findRecipesProducing(ItemKey target);

    /**
     * Optional O(E) forward-reachability closure from current stock &amp; stations.
     * Returns null when not supported (e.g. simple mock recipe sources in unit tests).
     */
    default ReachabilityMap computeReachability(Map<ItemKey, Integer> initialStock, List<WorldStation> availableStations) {
        return null;
    }
}
