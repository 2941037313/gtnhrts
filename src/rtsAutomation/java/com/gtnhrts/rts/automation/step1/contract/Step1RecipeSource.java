package com.gtnhrts.rts.automation.step1.contract;

import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.List;
import java.util.Optional;

/**
 * W4 contract: real, world-scoped recipe index for the first-step vanilla crafting loop.
 * The index is read on the client thread and never exposes static/fake stock.
 */
public interface Step1RecipeSource {

    /** Monotonic index revision; changes when the registry scan is refreshed. */
    long revision();

    Optional<Recipe> recipe(RecipeId id);

    List<Recipe> recipesProducing(ResourceKey output);

    /** Exact placement layout for a 3x3-capable crafting recipe, when known. */
    Optional<GridLayout> layout(RecipeId id);

    /**
     * Row-major placement: {@code slotToInput.get(i)} is the index into {@link Recipe#inputs()}
     * for grid cell {@code i}, or {@code -1} for an empty cell. Width/height are 1..3.
     */
    record GridLayout(RecipeId recipeId, int width, int height, List<Integer> slotToInput) {
        public GridLayout {
            if (recipeId == null) throw new IllegalArgumentException("recipeId");
            if (width < 1 || width > 3 || height < 1 || height > 3) {
                throw new IllegalArgumentException("grid width/height must be in [1,3]");
            }
            if (slotToInput == null || slotToInput.size() != width * height) {
                throw new IllegalArgumentException("slotToInput size mismatch");
            }
            slotToInput = List.copyOf(slotToInput);
        }
    }
}
