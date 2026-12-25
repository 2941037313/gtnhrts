package com.gtnhrts.rts.test.autocore.recipe.favorite;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteDiff;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteMatchStatus;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteMatcher;
import com.gtnhrts.rts.autocore.recipe.favorite.RecipeSelectionSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

class FavoriteMatcherTest {

    @Test
    void exactMatchUsesRecipeIdAndFullFeatureKey() {
        RecipeSelectionSnapshot imported = RecipeSelectionSnapshot.of(FavoriteFixtures.recipeA());
        FavoriteMatcher.Resolution resolution = FavoriteMatcher.resolve(imported,
                FavoriteFixtures.catalog(FavoriteFixtures.recipeA()));
        assertEquals(FavoriteMatchStatus.EXACT, resolution.status());
        assertNotNull(resolution.resolvedRecipe());
        assertEquals(FavoriteFixtures.recipeA().id(), resolution.resolvedRecipe().id());
        assertTrue(resolution.diff().isEmpty());
        assertEquals(FavoriteMatcher.featureKey(FavoriteFixtures.recipeA()),
                ResolutionAccess.feature(imported));
    }

    @Test
    void featureChangesProduceGranularDiffs() {
        RecipeSelectionSnapshot imported = RecipeSelectionSnapshot.of(FavoriteFixtures.recipeA());
        FavoriteMatcher.Resolution chance = FavoriteMatcher.resolve(imported,
                FavoriteFixtures.catalog(FavoriteFixtures.recipeAChance()));
        assertEquals(FavoriteMatchStatus.FIELD_CHANGED, chance.status());
        assertEquals(1, chance.diff().size());
        FavoriteDiff diff = chance.diff().get(0);
        assertEquals("recipe.outputs[0].chanceBp", diff.field());
        assertEquals("10000", diff.before());
        assertEquals("8000", diff.after());
        assertNotNull(chance.resolvedRecipe());
        assertEquals(8000, chance.resolvedRecipe().outputs().get(0).chanceBp());

        FavoriteMatcher.Resolution machine = FavoriteMatcher.resolve(imported,
                FavoriteFixtures.catalog(FavoriteFixtures.recipeAManyChanges()));
        assertEquals(FavoriteMatchStatus.FIELD_CHANGED, machine.status());
        List<String> fields = machine.diff().stream().map(FavoriteDiff::field).toList();
        assertTrue(fields.contains("recipe.machineGroup"));
        assertTrue(fields.contains("recipe.durationTicks"));
        assertTrue(fields.contains("recipe.conditions.minTier"));
        assertTrue(fields.contains("recipe.conditions.cleanroom"));
        assertTrue(fields.contains("recipe.outputs[0].chanceBp"));
        assertFalse(fields.contains("recipe.inputs[0].count"), "unchanged fields are not listed");
    }

    @Test
    void onlySingleEquivalentCandidateMayBeRebound() {
        RecipeSelectionSnapshot imported = RecipeSelectionSnapshot.of(FavoriteFixtures.recipeA());
        FavoriteMatcher.Resolution unique = FavoriteMatcher.resolve(imported,
                FavoriteFixtures.catalog(FavoriteFixtures.recipeBEquivalent()));
        assertEquals(FavoriteMatchStatus.EQUIVALENT_REBIND, unique.status());
        assertNotNull(unique.resolvedRecipe());
        assertEquals(FavoriteFixtures.recipeBEquivalent().id(), unique.resolvedRecipe().id());
        assertEquals(List.of(FavoriteFixtures.recipeBEquivalent().id()), unique.candidateRecipeIds());
        assertEquals(1, unique.diff().size());
        assertEquals("recipe.id", unique.diff().get(0).field());
        assertEquals("gt:assembler/circuit_a", unique.diff().get(0).before());
        assertEquals("gt:assembler/circuit_b", unique.diff().get(0).after());

        FavoriteMatcher.Resolution multiple = FavoriteMatcher.resolve(imported,
                FavoriteFixtures.catalog(FavoriteFixtures.recipeBEquivalent(),
                        FavoriteFixtures.recipeCEquivalent()));
        assertEquals(FavoriteMatchStatus.MULTIPLE_CANDIDATES, multiple.status());
        assertNull(multiple.resolvedRecipe());
        assertEquals(List.of(FavoriteFixtures.recipeBEquivalent().id(),
                        FavoriteFixtures.recipeCEquivalent().id()),
                multiple.candidateRecipeIds());
    }

    @Test
    void missingRecipeOrModIsUnavailableNotGuessedByName() {
        RecipeSelectionSnapshot imported = RecipeSelectionSnapshot.of(FavoriteFixtures.recipeA());
        FavoriteMatcher.Resolution missing = FavoriteMatcher.resolve(imported,
                FavoriteFixtures.catalog());
        assertEquals(FavoriteMatchStatus.RECIPE_UNAVAILABLE, missing.status());
        assertNull(missing.resolvedRecipe());
        assertTrue(missing.candidateRecipeIds().isEmpty());
        assertEquals(1, missing.diff().size());
        assertEquals("<unavailable>", missing.diff().get(0).after());

        // Same target product but different feature vector is not an equivalent recipe.
        FavoriteMatcher.Resolution different = FavoriteMatcher.resolve(imported,
                FavoriteFixtures.catalog(FavoriteFixtures.recipeChanceWire()));
        assertEquals(FavoriteMatchStatus.RECIPE_UNAVAILABLE, different.status());
    }

    @Test
    void changedExistingIdWithAnotherEquivalentOffersExplicitRebind() {
        RecipeSelectionSnapshot imported = RecipeSelectionSnapshot.of(FavoriteFixtures.recipeA());
        FavoriteMatcher.Resolution resolution = FavoriteMatcher.resolve(imported,
                FavoriteFixtures.catalog(FavoriteFixtures.recipeAChance(),
                        FavoriteFixtures.recipeBEquivalent()));
        assertEquals(FavoriteMatchStatus.EQUIVALENT_REBIND, resolution.status());
        assertNotNull(resolution.resolvedRecipe());
        assertEquals(FavoriteFixtures.recipeBEquivalent().id(), resolution.resolvedRecipe().id());
    }

    /** Tiny accessor keeps the production API surface minimal while checking snapshot stability. */
    private static final class ResolutionAccess {
        static String feature(RecipeSelectionSnapshot snapshot) {
            return snapshot.featureKey();
        }
    }
}
