package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.recipe.RecipeId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public final class CraftingGridLayoutIndex {
    private final Map<RecipeId, CraftingGridLayout> layouts;

    public CraftingGridLayoutIndex(List<CraftingGridLayout> layouts) {
        Objects.requireNonNull(layouts, "layouts");
        Map<RecipeId, CraftingGridLayout> map = new LinkedHashMap<>();
        for (CraftingGridLayout layout : layouts) {
            Objects.requireNonNull(layout, "layout");
            if (map.put(layout.recipeId(), layout) != null) {
                throw new IllegalArgumentException("duplicate layout recipeId: " + layout.recipeId().canonical());
            }
        }
        this.layouts = Map.copyOf(map);
    }

    public static CraftingGridLayoutIndex empty() { return new CraftingGridLayoutIndex(List.of()); }

    public Optional<CraftingGridLayout> layoutOf(RecipeId recipeId) {
        return recipeId == null ? Optional.empty() : Optional.ofNullable(layouts.get(recipeId));
    }

    public List<CraftingGridLayout> all() {
        List<CraftingGridLayout> all = new ArrayList<>(layouts.values());
        all.sort(Comparator.comparing(layout -> layout.recipeId().canonical()));
        return List.copyOf(all);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof CraftingGridLayoutIndex index && layouts.equals(index.layouts);
    }

    @Override
    public int hashCode() {
        return layouts.hashCode();
    }
}
