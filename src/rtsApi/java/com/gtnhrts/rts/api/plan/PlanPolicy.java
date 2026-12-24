package com.gtnhrts.rts.api.plan;

import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Deterministic planning policy; unsupported tie-break versions fail closed. */
public record PlanPolicy(
        PlanMode mode,
        Map<ResourceKey, RecipeId> pins,
        boolean allowRecycle,
        boolean allowChancedTarget,
        boolean allowUnverifiedStation,
        List<CostTerm> costOrder,
        String tieBreakVersion) {

    private static final String TIE_BREAK_VERSION = "v1";

    public PlanPolicy {
        Objects.requireNonNull(mode, "mode");
        pins = copyPins(pins);
        costOrder = List.copyOf(Objects.requireNonNull(costOrder, "costOrder"));
        if (costOrder.isEmpty()) {
            throw new IllegalArgumentException("costOrder must not be empty");
        }
        EnumSet<CostTerm> seen = EnumSet.noneOf(CostTerm.class);
        for (CostTerm term : costOrder) {
            if (!seen.add(term)) {
                throw new IllegalArgumentException("costOrder must not contain duplicates");
            }
        }
        if (costOrder.get(costOrder.size() - 1) != CostTerm.RECIPE_ID) {
            throw new IllegalArgumentException("costOrder must end with RECIPE_ID");
        }
        Objects.requireNonNull(tieBreakVersion, "tieBreakVersion");
        if (!TIE_BREAK_VERSION.equals(tieBreakVersion)) {
            throw new IllegalArgumentException("tieBreakVersion must be v1");
        }
    }

    private static Map<ResourceKey, RecipeId> copyPins(Map<ResourceKey, RecipeId> source) {
        Objects.requireNonNull(source, "pins");
        LinkedHashMap<ResourceKey, RecipeId> copy = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, RecipeId> entry : source.entrySet()) {
            ResourceKey key = Objects.requireNonNull(entry.getKey(), "pin key");
            RecipeId recipe = Objects.requireNonNull(entry.getValue(), "pin recipe");
            copy.put(key, recipe);
        }
        return Collections.unmodifiableMap(copy);
    }
}
