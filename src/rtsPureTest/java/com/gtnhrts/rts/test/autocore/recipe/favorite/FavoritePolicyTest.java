package com.gtnhrts.rts.test.autocore.recipe.favorite;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteEntry;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoritePolicy;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteSelectionMode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FavoritePolicyTest {

    @Test
    void explicitPinnedFavoriteAddsOnlyPlanPinAndPreservesOtherPolicy() {
        PlanPolicy base = FavoriteFixtures.basePolicy(Map.of(), false);
        FavoriteEntry favorite = FavoriteFixtures.entry("circuit-a", "Circuit A",
                FavoriteFixtures.recipeA(), FavoriteSelectionMode.PINNED);
        FavoritePolicy.Result result = FavoritePolicy.apply(base, List.of(favorite),
                FavoriteFixtures.catalog(FavoriteFixtures.recipeA()));
        assertTrue(result.changed());
        assertTrue(result.conflicts().isEmpty());
        assertEquals(1, result.policy().pins().size());
        assertEquals(FavoriteFixtures.recipeA().id(),
                result.policy().pins().get(FavoriteFixtures.CIRCUIT));
        assertTrue(base.pins().isEmpty(), "base policy is immutable");
        assertEquals(base.mode(), result.policy().mode());
        assertEquals(base.allowRecycle(), result.policy().allowRecycle());
        assertEquals(base.allowChancedTarget(), result.policy().allowChancedTarget());
        assertEquals(base.allowUnverifiedStation(), result.policy().allowUnverifiedStation());
        assertEquals(base.costOrder(), result.policy().costOrder());
        assertEquals(base.tieBreakVersion(), result.policy().tieBreakVersion());
    }

    @Test
    void preferredAndManualFavoritesAreAdvisoryOnly() {
        FavoriteEntry preferred = FavoriteFixtures.entry("preferred", "Preferred A",
                FavoriteFixtures.recipeA(), FavoriteSelectionMode.PREFERRED);
        FavoriteEntry manual = FavoriteFixtures.entry("manual", "Manual B",
                FavoriteFixtures.recipeBEquivalent(), FavoriteSelectionMode.MANUAL);
        PlanPolicy base = FavoriteFixtures.basePolicy(Map.of(), false);
        var catalog = FavoriteFixtures.catalog(FavoriteFixtures.recipeA(),
                FavoriteFixtures.recipeBEquivalent());
        FavoritePolicy.Result result = FavoritePolicy.apply(base, List.of(manual, preferred), catalog);
        assertFalse(result.changed());
        assertSame(base, result.policy());
        assertTrue(result.conflicts().isEmpty());

        Map<ResourceKey, List<RecipeId>> advisory =
                FavoritePolicy.advisoryPreferences(List.of(manual, preferred));
        assertEquals(List.of(FavoriteFixtures.recipeA().id(),
                        FavoriteFixtures.recipeBEquivalent().id()),
                advisory.get(FavoriteFixtures.CIRCUIT));
        assertFalse(advisory.containsKey(FavoriteFixtures.WIRE));
    }

    @Test
    void callerExistingPinWinsAndReportsConflict() {
        PlanPolicy base = FavoriteFixtures.basePolicy(
                Map.of(FavoriteFixtures.CIRCUIT, FavoriteFixtures.recipeBEquivalent().id()), false);
        FavoriteEntry favorite = FavoriteFixtures.entry("circuit-a", "Circuit A",
                FavoriteFixtures.recipeA(), FavoriteSelectionMode.PINNED);
        FavoritePolicy.Result result = FavoritePolicy.apply(base, List.of(favorite),
                FavoriteFixtures.catalog(FavoriteFixtures.recipeA(),
                        FavoriteFixtures.recipeBEquivalent()));
        assertFalse(result.changed());
        assertSame(base, result.policy());
        assertEquals(1, result.conflicts().size());
        assertEquals("base_pin_conflict", result.conflicts().get(0).reason());
        assertEquals("rts.automation.favorite.conflict.base_pin_conflict",
                result.conflicts().get(0).messageKey());
        assertEquals(FavoriteFixtures.recipeBEquivalent().id(),
                result.policy().pins().get(FavoriteFixtures.CIRCUIT));
    }

    @Test
    void conflictingFavoritePinsProduceNoPinAndExplicitConflict() {
        FavoriteEntry a = FavoriteFixtures.entry("favorite-a", "Circuit A",
                FavoriteFixtures.recipeA(), FavoriteSelectionMode.PINNED);
        FavoriteEntry b = FavoriteFixtures.entry("favorite-b", "Circuit B",
                FavoriteFixtures.recipeBEquivalent(), FavoriteSelectionMode.PINNED);
        PlanPolicy base = FavoriteFixtures.basePolicy(Map.of(), false);
        FavoritePolicy.Result result = FavoritePolicy.apply(base, List.of(b, a),
                FavoriteFixtures.catalog(FavoriteFixtures.recipeA(),
                        FavoriteFixtures.recipeBEquivalent()));
        assertFalse(result.changed());
        assertSame(base, result.policy());
        assertTrue(result.policy().pins().isEmpty());
        assertEquals(1, result.conflicts().size());
        assertEquals("favorite_pin_conflict", result.conflicts().get(0).reason());
    }

    @Test
    void recyclePinnedFavoriteIsRejectedUnlessRecycleIsExplicitlyAllowed() {
        FavoriteEntry recycle = FavoriteFixtures.entry("recycle-a", "Scrap circuit",
                FavoriteFixtures.recipeRecycle(), FavoriteSelectionMode.PINNED);
        var catalog = FavoriteFixtures.catalog(FavoriteFixtures.recipeRecycle());
        PlanPolicy disabled = FavoriteFixtures.basePolicy(Map.of(), false);
        FavoritePolicy.Result rejected = FavoritePolicy.apply(disabled, List.of(recycle), catalog);
        assertFalse(rejected.changed());
        assertEquals(1, rejected.conflicts().size());
        assertEquals("recycle_disabled", rejected.conflicts().get(0).reason());

        PlanPolicy enabled = FavoriteFixtures.basePolicy(Map.of(), true);
        FavoritePolicy.Result allowed = FavoritePolicy.apply(enabled, List.of(recycle), catalog);
        assertTrue(allowed.changed());
        assertTrue(allowed.conflicts().isEmpty());
        assertEquals(FavoriteFixtures.recipeRecycle().id(),
                allowed.policy().pins().get(FavoriteFixtures.CIRCUIT));
        assertTrue(allowed.policy().allowRecycle());
    }

    @Test
    void changedOrUnavailableLiveRecipeIsNotSilentlyPinned() {
        FavoriteEntry favorite = FavoriteFixtures.entry("circuit-a", "Circuit A",
                FavoriteFixtures.recipeA(), FavoriteSelectionMode.PINNED);
        PlanPolicy base = FavoriteFixtures.basePolicy(Map.of(), false);
        FavoritePolicy.Result changed = FavoritePolicy.apply(base, List.of(favorite),
                FavoriteFixtures.catalog(FavoriteFixtures.recipeAChance()));
        assertFalse(changed.changed());
        assertEquals("recipe_changed", changed.conflicts().get(0).reason());

        FavoritePolicy.Result missing = FavoritePolicy.apply(base, List.of(favorite),
                FavoriteFixtures.catalog());
        assertFalse(missing.changed());
        assertEquals("recipe_unavailable", missing.conflicts().get(0).reason());
    }
}
