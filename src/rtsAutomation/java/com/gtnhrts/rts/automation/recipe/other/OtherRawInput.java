package com.gtnhrts.rts.automation.recipe.other;

import com.gtnhrts.rts.api.recipe.IngredientUse;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;

public record OtherRawInput(List<ItemKey> anyOfItems, List<FluidKey> anyOfFluids,
        int count, IngredientUse use, int chanceCode, int batchQuantum, int toolUsesPerBatch) {
    public OtherRawInput {
        anyOfItems = list(anyOfItems, "anyOfItems");
        anyOfFluids = list(anyOfFluids, "anyOfFluids");
    }
    private static <T> List<T> list(List<T> source, String name) {
        if (source == null) throw new IllegalArgumentException(name + " must not be null");
        List<T> copy = new ArrayList<>();
        for (T value : source) {
            if (value == null) throw new IllegalArgumentException(name + " element must not be null");
            copy.add(value);
        }
        return List.copyOf(copy);
    }
}
