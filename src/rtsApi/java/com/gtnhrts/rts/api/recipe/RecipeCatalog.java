package com.gtnhrts.rts.api.recipe;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Immutable recipe catalog with diagnostics and simple read-only lookups. */
public record RecipeCatalog(
        String catalogId,
        long revision,
        List<Recipe> recipes,
        List<PlanDiagnostic> diagnostics) {

    public RecipeCatalog {
        Objects.requireNonNull(catalogId, "catalogId");
        if (catalogId.isEmpty()) {
            throw new IllegalArgumentException("catalogId must not be empty");
        }
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        recipes = List.copyOf(Objects.requireNonNull(recipes, "recipes"));
        diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
    }

    public List<Recipe> byOutput(ResourceKey key) {
        Objects.requireNonNull(key, "key");
        List<Recipe> matches = new ArrayList<>();
        for (Recipe recipe : recipes) {
            for (OutputSpec output : recipe.outputs()) {
                if (key.equals(output.item()) || key.equals(output.fluid())) {
                    matches.add(recipe);
                    break;
                }
            }
        }
        return List.copyOf(matches);
    }

    public Optional<Recipe> byId(RecipeId id) {
        Objects.requireNonNull(id, "id");
        for (Recipe recipe : recipes) {
            if (recipe.id().equals(id)) {
                return Optional.of(recipe);
            }
        }
        return Optional.empty();
    }
}
