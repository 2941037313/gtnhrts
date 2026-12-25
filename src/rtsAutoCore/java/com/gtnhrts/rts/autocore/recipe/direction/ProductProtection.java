package com.gtnhrts.rts.autocore.recipe.direction;

import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.IngredientUse;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.*;

public final class ProductProtection {
    private ProductProtection() { }

    /** Protected keys are the goal key plus every reserved TOOL/CATALYST/CIRCUIT key. */
    public static Set<ResourceKey> protectedKeys(Goal goal, PlanPolicy policy,
            Set<ResourceKey> reservedToolKeys) {
        if (goal == null) throw new IllegalArgumentException("goal must not be null");
        if (policy == null) throw new IllegalArgumentException("policy must not be null");
        if (reservedToolKeys == null) throw new IllegalArgumentException("reservedToolKeys must not be null");
        TreeMap<String, ResourceKey> sorted = new TreeMap<>();
        sorted.put(requireKey(goal.key(), "goal key").canonical(), goal.key());
        for (ResourceKey key : reservedToolKeys) {
            ResourceKey valid = requireKey(key, "reserved key");
            sorted.put(valid.canonical(), valid);
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(sorted.values()));
    }

    /** True only when a CONSUME ingredient has an alternative equal to one of keys. */
    public static boolean isConsumed(Recipe recipe, Set<ResourceKey> keys) {
        if (recipe == null) throw new IllegalArgumentException("recipe must not be null");
        if (keys == null) throw new IllegalArgumentException("keys must not be null");
        Set<String> canonicals = new HashSet<>();
        for (ResourceKey key : keys) canonicals.add(requireKey(key, "protected key").canonical());
        if (canonicals.isEmpty()) return false;
        for (Ingredient ingredient : recipe.inputs()) {
            if (ingredient == null || ingredient.use() != IngredientUse.CONSUME) continue;
            for (ResourceKey candidate : ingredientAlternatives(ingredient)) {
                if (canonicals.contains(candidate.canonical())) return true;
            }
        }
        return false;
    }

    public static boolean consumesGoal(Recipe recipe, Goal goal) {
        if (goal == null) throw new IllegalArgumentException("goal must not be null");
        return isConsumed(recipe, Set.of(requireKey(goal.key(), "goal key")));
    }

    static List<ResourceKey> ingredientAlternatives(Ingredient ingredient) {
        if (ingredient == null) throw new IllegalArgumentException("ingredient must not be null");
        List<ResourceKey> alternatives = new ArrayList<>();
        if (ingredient.anyOfItems() != null) alternatives.addAll(ingredient.anyOfItems());
        if (ingredient.anyOfFluids() != null) alternatives.addAll(ingredient.anyOfFluids());
        return alternatives;
    }

    private static ResourceKey requireKey(ResourceKey key, String label) {
        if (key == null) throw new IllegalArgumentException(label + " must not be null");
        if (key.canonical() == null || key.canonical().isBlank()) {
            throw new IllegalArgumentException(label + " canonical required");
        }
        return key;
    }
}
