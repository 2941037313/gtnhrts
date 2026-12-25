package com.gtnhrts.rts.autocore.recipe.favorite;

import com.gtnhrts.rts.api.recipe.Recipe;
import java.util.Objects;

/**
 * Immutable normalized recipe selection captured by a favorite. Alternatives, controller ids and
 * flags are put in canonical order; input/output slot order is preserved. {@code branchId} is an
 * optional advisory manual-branch label (empty for the ordinary branch). It never executes work.
 */
public record RecipeSelectionSnapshot(Recipe recipe, String branchId) {

    public RecipeSelectionSnapshot {
        recipe = FavoriteRules.canonicalRecipe(recipe);
        branchId = FavoriteRules.requireBranch(branchId);
    }

    public static RecipeSelectionSnapshot of(Recipe recipe) {
        return new RecipeSelectionSnapshot(recipe, "");
    }

    public RecipeSelectionSnapshot withBranch(String branch) {
        return new RecipeSelectionSnapshot(recipe, branch);
    }

    public String featureKey() {
        return FavoriteJson.featureKey(recipe);
    }
}
