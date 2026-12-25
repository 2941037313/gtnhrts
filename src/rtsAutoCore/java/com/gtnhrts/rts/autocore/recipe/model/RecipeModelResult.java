package com.gtnhrts.rts.autocore.recipe.model;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.recipe.Recipe;
import java.util.List;
import java.util.Objects;

public record RecipeModelResult(boolean accepted, Recipe recipe, List<PlanDiagnostic> diagnostics) {
    public RecipeModelResult {
        if (accepted) {
            Objects.requireNonNull(recipe, "accepted recipe");
            diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
        } else {
            if (recipe != null) throw new IllegalArgumentException("rejected result must not carry a recipe");
            if (diagnostics == null || diagnostics.isEmpty()) {
                throw new IllegalArgumentException("rejected result needs diagnostics");
            }
            diagnostics = List.copyOf(diagnostics);
        }
    }
}
