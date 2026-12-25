package com.gtnhrts.rts.autocore.recipe.direction;

import com.gtnhrts.rts.api.recipe.RecipeId;
public record RouteRejection(RecipeId recipeId, RouteRejectionReason reason) {
    public RouteRejection {
        if (recipeId == null) throw new IllegalArgumentException("recipeId must not be null");
        if (reason == null) throw new IllegalArgumentException("reason must not be null");
    }
}
