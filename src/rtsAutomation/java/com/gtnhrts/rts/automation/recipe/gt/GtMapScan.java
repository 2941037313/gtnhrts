package com.gtnhrts.rts.automation.recipe.gt;

import java.util.*;

public record GtMapScan(String registeredName, List<GtRawRecipe> recipes) {
    public GtMapScan {
        if (registeredName == null || registeredName.isBlank()) {
            throw new IllegalArgumentException("registeredName required");
        }
        Objects.requireNonNull(recipes, "recipes");
        List<GtRawRecipe> copy = new ArrayList<>();
        for (GtRawRecipe recipe : recipes) copy.add(Objects.requireNonNull(recipe, "recipe"));
        recipes = List.copyOf(copy);
    }
}
