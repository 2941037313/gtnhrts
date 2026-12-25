package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.recipe.RecipeId;
import java.util.List;
import java.util.Objects;

public record CraftingGridLayout(RecipeId recipeId, int width, int height, List<Integer> slotToInput) {
    public CraftingGridLayout {
        Objects.requireNonNull(recipeId, "recipeId");
        if (width < 1 || width > 3 || height < 1 || height > 3) {
            throw new IllegalArgumentException("layout width/height must be in [1,3]");
        }
        Objects.requireNonNull(slotToInput, "slotToInput");
        if (slotToInput.size() != width * height) throw new IllegalArgumentException("slotToInput size mismatch");
        for (Integer index : slotToInput) {
            if (index == null || index < -1) throw new IllegalArgumentException("invalid slot mapping");
        }
        slotToInput = List.copyOf(slotToInput);
    }
}
