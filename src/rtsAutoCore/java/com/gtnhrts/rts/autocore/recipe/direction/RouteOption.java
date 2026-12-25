package com.gtnhrts.rts.autocore.recipe.direction;

import com.gtnhrts.rts.api.recipe.Recipe;
public record RouteOption(Recipe recipe, DirectionKind kind, boolean pinned, boolean probabilistic) {
    public RouteOption {
        if (recipe == null) throw new IllegalArgumentException("recipe must not be null");
        if (kind == null) throw new IllegalArgumentException("kind must not be null");
    }
}
