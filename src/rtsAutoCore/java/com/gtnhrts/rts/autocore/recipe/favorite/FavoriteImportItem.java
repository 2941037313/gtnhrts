package com.gtnhrts.rts.autocore.recipe.favorite;

import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeId;
import java.util.List;
import java.util.Objects;

/** One source row of an import with its status, field diffs, candidate and safe actions. */
public record FavoriteImportItem(
        int sourceIndex,
        String name,
        FavoriteMatchStatus matchStatus,
        List<FavoriteDiff> diff,
        Recipe resolvedRecipe,
        List<FavoriteAction> actions,
        boolean applied,
        String assignedId,
        String assignedName,
        List<RecipeId> candidateRecipeIds) {

    public FavoriteImportItem {
        if (sourceIndex < -1) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(matchStatus, "matchStatus");
        diff = List.copyOf(Objects.requireNonNull(diff, "diff"));
        actions = List.copyOf(Objects.requireNonNull(actions, "actions"));
        candidateRecipeIds = List.copyOf(Objects.requireNonNull(candidateRecipeIds,
                "candidateRecipeIds"));
        if (!diff.isEmpty() || !actions.isEmpty() || !candidateRecipeIds.isEmpty()) {
            // Lists are copied above; null elements are rejected by List.copyOf.
        }
    }

    public static FavoriteImportItem simple(int sourceIndex, String name, FavoriteMatchStatus status,
            List<FavoriteDiff> diff, Recipe resolved, List<FavoriteAction> actions) {
        return new FavoriteImportItem(sourceIndex, name, status, diff, resolved, actions, false,
                null, null, List.of());
    }
}
