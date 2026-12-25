package com.gtnhrts.rts.autocore.recipe.favorite;

import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.core.store.CanonicalJson;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Recipe-feature matcher. Identity is checked first; when it is absent or changed, only a single
 * feature-equivalent catalog candidate can be proposed for explicit rebind. It never guesses from
 * a display name or a target product alone.
 */
public final class FavoriteMatcher {

    private FavoriteMatcher() {}

    public record Resolution(
            FavoriteMatchStatus status,
            Recipe resolvedRecipe,
            List<FavoriteDiff> diff,
            List<RecipeId> candidateRecipeIds) {

        public Resolution {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(diff, "diff");
            Objects.requireNonNull(candidateRecipeIds, "candidateRecipeIds");
            diff = List.copyOf(diff);
            candidateRecipeIds = List.copyOf(candidateRecipeIds);
        }

        public boolean resolved() {
            return resolvedRecipe != null;
        }
    }

    public static final class Index {
        private final RecipeCatalog catalog;
        private final Map<RecipeId, List<Recipe>> byId = new HashMap<>();
        private final Map<String, List<Recipe>> byFeature = new HashMap<>();

        private Index(RecipeCatalog catalog) {
            this.catalog = catalog;
            for (Recipe raw : catalog.recipes()) {
                Recipe recipe;
                try {
                    recipe = FavoriteRules.canonicalRecipe(raw);
                } catch (RuntimeException invalid) {
                    continue;
                }
                String feature;
                try {
                    feature = FavoriteJson.featureKey(recipe);
                } catch (RuntimeException invalid) {
                    continue;
                }
                byId.computeIfAbsent(recipe.id(), ignored -> new ArrayList<>()).add(recipe);
                byFeature.computeIfAbsent(feature, ignored -> new ArrayList<>()).add(recipe);
            }
            Comparator<Recipe> order = Comparator
                    .comparing((Recipe recipe) -> recipe.id().canonical())
                    .thenComparing(recipe -> canonicalOrder(recipe));
            for (List<Recipe> list : byId.values()) {
                list.sort(order);
            }
            for (List<Recipe> list : byFeature.values()) {
                list.sort(order);
            }
        }

        public RecipeCatalog catalog() {
            return catalog;
        }

        public Resolution resolve(RecipeSelectionSnapshot imported) {
            return resolve(imported, -1);
        }

        public Resolution resolve(RecipeSelectionSnapshot imported, int sourceIndex) {
            Objects.requireNonNull(imported, "imported");
            RecipeSelectionSnapshot canonical;
            String wantedFeature;
            try {
                canonical = imported;
                wantedFeature = imported.featureKey();
            } catch (RuntimeException invalid) {
                return new Resolution(FavoriteMatchStatus.INVALID, null, List.of(), List.of());
            }
            String oldId = canonical.recipe().id().canonical();
            List<Recipe> sameId = byId.getOrDefault(canonical.recipe().id(), List.of());
            for (Recipe recipe : sameId) {
                if (wantedFeature.equals(FavoriteJson.featureKey(recipe))) {
                    return new Resolution(FavoriteMatchStatus.EXACT, recipe, List.of(), List.of());
                }
            }
            List<Recipe> equivalents = byFeature.getOrDefault(wantedFeature, List.of());
            if (!equivalents.isEmpty()) {
                if (equivalents.size() == 1) {
                    Recipe candidate = equivalents.get(0);
                    if (candidate.id().equals(canonical.recipe().id())) {
                        // Already handled above; retain an explicit exact result for defensive paths.
                        return new Resolution(FavoriteMatchStatus.EXACT, candidate, List.of(), List.of());
                    }
                    List<FavoriteDiff> diff = List.of(new FavoriteDiff(sourceIndex, "recipe.id",
                            oldId, candidate.id().canonical()));
                    return new Resolution(FavoriteMatchStatus.EQUIVALENT_REBIND, candidate, diff,
                            List.of(candidate.id()));
                }
                return new Resolution(FavoriteMatchStatus.MULTIPLE_CANDIDATES, null,
                        List.of(new FavoriteDiff(sourceIndex, "recipe.id", oldId, "<multiple>")),
                        distinctIds(equivalents));
            }
            if (!sameId.isEmpty()) {
                Set<String> featureSet = new LinkedHashSet<>();
                for (Recipe recipe : sameId) {
                    featureSet.add(FavoriteJson.featureKey(recipe));
                }
                if (sameId.size() == 1 || featureSet.size() == 1) {
                    Recipe candidate = sameId.get(0);
                    List<FavoriteDiff> diff = FavoriteJson.diffSnapshots(sourceIndex, canonical,
                            new RecipeSelectionSnapshot(candidate, canonical.branchId()));
                    return new Resolution(FavoriteMatchStatus.FIELD_CHANGED, candidate, diff,
                            List.of(candidate.id()));
                }
                return new Resolution(FavoriteMatchStatus.MULTIPLE_CANDIDATES, null,
                        JsonDiffSupport.idOnly(sourceIndex, oldId, "<multiple>"),
                        distinctIds(sameId));
            }
            return new Resolution(FavoriteMatchStatus.RECIPE_UNAVAILABLE, null,
                    JsonDiffSupport.idOnly(sourceIndex, oldId, "<unavailable>"), List.of());
        }

        private static List<RecipeId> distinctIds(List<Recipe> recipes) {
            TreeSet<String> ids = new TreeSet<>();
            for (Recipe recipe : recipes) {
                ids.add(recipe.id().canonical());
            }
            List<RecipeId> result = new ArrayList<>();
            for (String id : ids) {
                result.add(new RecipeId(id));
            }
            return List.copyOf(result);
        }
    }

    /** Small helper keeps the matcher independent of any importer state. */
    private static final class JsonDiffSupport {
        static List<FavoriteDiff> idOnly(int sourceIndex, String before, String after) {
            return List.of(new FavoriteDiff(sourceIndex, "recipe.id", before, after));
        }
    }

    public static Index index(RecipeCatalog catalog) {
        return new Index(Objects.requireNonNull(catalog, "catalog"));
    }

    public static Resolution resolve(RecipeSelectionSnapshot imported, RecipeCatalog catalog) {
        return index(catalog).resolve(imported, -1);
    }

    public static String featureKey(Recipe recipe) {
        Objects.requireNonNull(recipe, "recipe");
        return FavoriteJson.featureKey(recipe);
    }

    private static String canonicalOrder(Recipe recipe) {
        return CanonicalJson.stringify(FavoriteJson.encodeRecipe(recipe));
    }
}
