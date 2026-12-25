package com.gtnhrts.rts.automation.recipe.gt;

import com.gtnhrts.rts.api.recipe.RecipeId;
import java.util.*;

public final class GtRecipeLayoutIndex {
    private final Map<RecipeId, GtRecipeLayout> layouts;
    public GtRecipeLayoutIndex(List<GtRecipeLayout> source) {
        Objects.requireNonNull(source, "layouts");
        Map<RecipeId, GtRecipeLayout> map = new LinkedHashMap<>();
        for (GtRecipeLayout layout : source) {
            Objects.requireNonNull(layout, "layout");
            if (map.put(layout.recipeId(), layout) != null) {
                throw new IllegalArgumentException("duplicate GT layout recipeId: " + layout.recipeId().canonical());
            }
        }
        this.layouts = Map.copyOf(map);
    }
    public static GtRecipeLayoutIndex empty() { return new GtRecipeLayoutIndex(List.of()); }
    public Optional<GtRecipeLayout> layoutOf(RecipeId recipeId) {
        return recipeId == null ? Optional.empty() : Optional.ofNullable(layouts.get(recipeId));
    }
    public List<GtRecipeLayout> all() {
        List<GtRecipeLayout> all = new ArrayList<>(layouts.values());
        all.sort(Comparator.comparing(l -> l.recipeId().canonical()));
        return List.copyOf(all);
    }
    @Override public boolean equals(Object other) {
        return other instanceof GtRecipeLayoutIndex index && layouts.equals(index.layouts);
    }
    @Override public int hashCode() { return layouts.hashCode(); }
}
