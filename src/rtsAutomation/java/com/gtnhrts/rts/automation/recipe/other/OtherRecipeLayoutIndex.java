package com.gtnhrts.rts.automation.recipe.other;

import com.gtnhrts.rts.api.recipe.RecipeId;
import java.util.*;

public final class OtherRecipeLayoutIndex {
    private final Map<RecipeId, OtherRecipeLayout> layouts;
    public OtherRecipeLayoutIndex(List<OtherRecipeLayout> source) {
        if (source == null) throw new IllegalArgumentException("layouts must not be null");
        Map<RecipeId, OtherRecipeLayout> map = new LinkedHashMap<>();
        for (OtherRecipeLayout layout : source) {
            if (layout == null) throw new IllegalArgumentException("layout must not be null");
            if (map.put(layout.recipeId(), layout) != null) {
                throw new IllegalArgumentException("duplicate layout recipeId: " + layout.recipeId().canonical());
            }
        }
        this.layouts = Collections.unmodifiableMap(map);
    }
    public static OtherRecipeLayoutIndex empty() { return new OtherRecipeLayoutIndex(List.of()); }
    public Optional<OtherRecipeLayout> layoutOf(RecipeId recipeId) {
        return recipeId == null ? Optional.empty() : Optional.ofNullable(layouts.get(recipeId));
    }
    public List<OtherRecipeLayout> all() {
        List<OtherRecipeLayout> all = new ArrayList<>(layouts.values());
        all.sort(Comparator.comparing(l -> l.recipeId().canonical()));
        return List.copyOf(all);
    }
    @Override public boolean equals(Object other) {
        return other instanceof OtherRecipeLayoutIndex index && layouts.equals(index.layouts);
    }
    @Override public int hashCode() { return layouts.hashCode(); }
}
