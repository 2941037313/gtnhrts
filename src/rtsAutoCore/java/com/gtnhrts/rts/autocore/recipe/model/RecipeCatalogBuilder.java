package com.gtnhrts.rts.autocore.recipe.model;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Single-threaded deterministic catalog assembly; build() is repeatable and does not mutate inputs. */
public final class RecipeCatalogBuilder {
    private final String catalogId;
    private final long revision;
    private final RecipeModelLimits limits;
    private final List<Recipe> accepted = new ArrayList<>();
    private final List<PlanDiagnostic> diagnostics = new ArrayList<>();

    public RecipeCatalogBuilder(String catalogId, long revision, RecipeModelLimits limits) {
        if (catalogId == null || catalogId.isEmpty()) throw new IllegalArgumentException("catalogId required");
        if (revision < 0L) throw new IllegalArgumentException("revision must be >= 0");
        this.catalogId = catalogId;
        this.revision = revision;
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    public RecipeModelResult add(Recipe raw) {
        RecipeModelResult result = RecipeModelNormalizer.normalize(raw, limits);
        diagnostics.addAll(result.diagnostics());
        if (result.accepted()) accepted.add(result.recipe());
        return result;
    }

    public void addCatalog(RecipeCatalog source) {
        Objects.requireNonNull(source, "source");
        diagnostics.addAll(source.diagnostics());
        for (Recipe recipe : source.recipes()) add(recipe);
    }

    public RecipeCatalog build() {
        Map<String, List<Recipe>> groups = new LinkedHashMap<>();
        for (Recipe recipe : accepted) {
            groups.computeIfAbsent(RecipeStableKeys.recipeKey(recipe), key -> new ArrayList<>()).add(recipe);
        }
        List<Recipe> kept = new ArrayList<>();
        List<PlanDiagnostic> outDiagnostics = new ArrayList<>(diagnostics);
        for (Map.Entry<String, List<Recipe>> entry : groups.entrySet()) {
            String recipeKey = entry.getKey();
            List<Recipe> group = entry.getValue();
            String firstContent = RecipeStableKeys.contentKey(group.get(0));
            boolean same = true;
            for (int i = 1; i < group.size(); i++) {
                if (!firstContent.equals(RecipeStableKeys.contentKey(group.get(i)))) {
                    same = false;
                    break;
                }
            }
            if (!same) {
                outDiagnostics.add(RecipeModelDiagnostics.diagnostic(RecipeModelDiagnostics.INVALID,
                        PlanSeverity.ERROR, "duplicate_conflict", recipeKey,
                        Map.of("recipeId", recipeKey, "count", group.size())));
            } else {
                kept.add(group.get(0));
            }
        }
        kept.sort(Comparator.comparing(RecipeStableKeys::recipeKey));
        int received = kept.size();
        if (received > limits.maxRecipes()) {
            kept = new ArrayList<>(kept.subList(0, limits.maxRecipes()));
            outDiagnostics.add(RecipeModelDiagnostics.diagnostic(RecipeModelDiagnostics.INVALID,
                    PlanSeverity.ERROR, "limit_exceeded", catalogId,
                    Map.of("maxRecipes", limits.maxRecipes(), "received", received)));
        }
        return new RecipeCatalog(catalogId, revision, List.copyOf(kept),
                RecipeModelDiagnostics.sorted(outDiagnostics));
    }
}
