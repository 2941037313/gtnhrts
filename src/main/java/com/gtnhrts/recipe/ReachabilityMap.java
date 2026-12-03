package com.gtnhrts.recipe;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Result of O(E) forward-reachability closure (Horn-SAT) from current base stock &amp; available stations.
 * Gives instant O(1) pruning of unreachable late-game recipes (e.g. Advanced SMD / PBI / Oganesson)
 * and minimum crafting depth guidance to prevent cycles (e.g. Rod -> Long Rod -> Rod).
 */
public final class ReachabilityMap {
    private final Map<String, Integer> exactDepth;
    private final Map<String, Integer> wildcardDepth;

    public ReachabilityMap(Map<String, Integer> exactDepth, Map<String, Integer> wildcardDepth) {
        this.exactDepth = exactDepth == null ? Collections.emptyMap() : new HashMap<>(exactDepth);
        this.wildcardDepth = wildcardDepth == null ? Collections.emptyMap() : new HashMap<>(wildcardDepth);
    }

    public int size() {
        return exactDepth.size();
    }

    /**
     * Returns minimum synthesis depth (0 = in base stock, >=1 = craftable), or -1 if unreachable.
     *
     * <p>Note: concrete metadata queries never fall back to {@code @32767}; otherwise owning
     * e.g. Birch Log ({@code log@2}) would falsely mark Oak Log ({@code log@0}) reachable at depth 0,
     * and owning one Tinkers' pattern/cast meta would falsely mark all missing patterns reachable.</p>
     */
    public int getDepth(ItemKey key) {
        if (key == null) return -1;
        if (key.meta == ItemKey.WILDCARD_META) {
            Integer w = wildcardDepth.get(key.registryId);
            if (w != null) return w;
            Integer ew = exactDepth.get(key.registryId + "@" + ItemKey.WILDCARD_META);
            return ew != null ? ew : -1;
        }
        Integer d = exactDepth.get(key.canonicalKey());
        return d != null ? d : -1;
    }

    public boolean isReachable(ItemKey key) {
        return getDepth(key) >= 0;
    }

    /**
     * Returns minimum reachable depth among all alternatives of {@code spec}, or -1 if none are reachable.
     */
    public int getIngredientDepth(IngredientSpec spec) {
        if (spec == null || spec.isProgrammedCircuit) return 0;
        int best = Integer.MAX_VALUE;
        for (ItemKey alt : spec.alternatives) {
            int d = getDepth(alt);
            if (d >= 0 && d < best) {
                best = d;
            }
        }
        return best == Integer.MAX_VALUE ? -1 : best;
    }

    /**
     * Returns {@code 1 + max(input depths)} if every input of {@code step} is reachable, or -1 if ANY input is unreachable.
     */
    public int getRecipeDepth(RecipeStep step) {
        if (step == null) return -1;
        int maxIn = 0;
        for (IngredientSpec in : step.inputs) {
            if (in.isProgrammedCircuit) continue;
            int d = getIngredientDepth(in);
            if (d < 0) return -1;
            if (d > maxIn) maxIn = d;
        }
        return maxIn + 1;
    }
}
