package com.gtnhrts.rts.automation.recipe.other;

import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;

public record OtherRecipeLayout(RecipeId recipeId, String sourceId,
        int gridWidth, int gridHeight, List<Integer> slotToInput,
        ItemKey toolInput, ItemKey castInput, ItemKey controllerSlot,
        ItemKey emptyContainer, ItemKey filledContainer, int containedFluidMb) {
    public OtherRecipeLayout {
        if (recipeId == null) throw new IllegalArgumentException("recipeId required");
        if (sourceId == null || sourceId.isBlank()) throw new IllegalArgumentException("sourceId required");
        if (gridWidth < 0 || gridHeight < 0 || containedFluidMb < 0) {
            throw new IllegalArgumentException("layout dimensions/containedFluidMb must be >= 0");
        }
        if (slotToInput == null) throw new IllegalArgumentException("slotToInput must not be null");
        List<Integer> slots = new ArrayList<>();
        for (Integer index : slotToInput) {
            if (index == null || index < -1) throw new IllegalArgumentException("invalid slotToInput entry");
            slots.add(index);
        }
        slotToInput = List.copyOf(slots);
        if ((gridWidth == 0) != (gridHeight == 0)) {
            throw new IllegalArgumentException("gridWidth/gridHeight must both be zero or both positive");
        }
        if (gridWidth > 0 && slotToInput.size() != gridWidth * gridHeight) {
            throw new IllegalArgumentException("slotToInput size must equal width*height");
        }
        if (gridWidth == 0 && !slotToInput.isEmpty()) {
            throw new IllegalArgumentException("non-grid layout must not carry slotToInput");
        }
    }
}
