package com.gtnhrts.rts.api.plan;

import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.List;
import java.util.Objects;

/** Evidence for a proven shortage, never for an unfinished budgeted search. */
public record ShortageProof(
        ResourceKey resource,
        int required,
        int available,
        ShortageCause cause,
        List<RecipeId> routesConsidered,
        List<ResourceKey> alternatives,
        List<String> proofSteps) {

    public ShortageProof {
        Objects.requireNonNull(resource, "resource");
        if (required < 0) {
            throw new IllegalArgumentException("required must be >= 0");
        }
        if (available < 0) {
            throw new IllegalArgumentException("available must be >= 0");
        }
        Objects.requireNonNull(cause, "cause");
        routesConsidered = List.copyOf(Objects.requireNonNull(routesConsidered, "routesConsidered"));
        alternatives = List.copyOf(Objects.requireNonNull(alternatives, "alternatives"));
        proofSteps = List.copyOf(Objects.requireNonNull(proofSteps, "proofSteps"));
    }
}
