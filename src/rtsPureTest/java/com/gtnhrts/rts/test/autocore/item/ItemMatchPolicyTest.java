package com.gtnhrts.rts.test.autocore.item;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.autocore.item.EquivalenceLookup;
import com.gtnhrts.rts.autocore.item.ItemMatchPolicy;
import com.gtnhrts.rts.autocore.item.MatchDecision;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ItemMatchPolicyTest {

    private static final ItemKey A = ItemKey.of("minecraft:iron_ingot", 0, "");
    private static final ItemKey B = ItemKey.of("minecraft:iron_ingot", 1, "");
    private static final ItemKey C = ItemKey.of("minecraft:iron_ingot", 0, "L1;");
    private static final ItemKey D = ItemKey.of("minecraft:gold_ingot", 0, "");

    private static final class Lookup implements EquivalenceLookup {
        private final Map<ItemKey, Set<String>> ores = new HashMap<>();
        private final Map<ItemKey, Set<String>> recipes = new HashMap<>();
        private boolean failOre;
        private boolean failRecipe;
        private boolean nullOre;

        @Override
        public Set<String> oreNames(ItemKey key) {
            if (failOre) {
                throw new IllegalStateException("raw lookup failure must be isolated");
            }
            if (nullOre) {
                return null;
            }
            return ores.getOrDefault(key, Set.of());
        }

        @Override
        public Set<String> recipeGroups(ItemKey key) {
            if (failRecipe) {
                throw new IllegalStateException("raw lookup failure must be isolated");
            }
            return recipes.getOrDefault(key, Set.of());
        }
    }

    @Test
    void exactModeComparesOnlyItemMetaAndCanonicalNbtEquality() {
        assertTrue(ItemMatchPolicy.exact(A, ItemKey.of("minecraft:iron_ingot", 0, "")));
        assertFalse(ItemMatchPolicy.exact(A, B));
        assertFalse(ItemMatchPolicy.exact(A, C));
        MatchDecision same = ItemMatchPolicy.match(A, ItemKey.of("minecraft:iron_ingot", 0, ""),
                MatchMode.EXACT, null);
        assertTrue(same.matched());
        assertEquals("exact", same.basis());
        assertFalse(same.evidenceMissing());
        assertTrue(same.executionAllowed());
        MatchDecision different = ItemMatchPolicy.match(A, B, MatchMode.EXACT, null);
        assertFalse(different.matched());
        assertFalse(different.evidenceMissing());
        assertFalse(different.executionAllowed());
    }

    @Test
    void oreAndRecipeModesRequireExplicitNamesFromTheInjectedLookup() {
        Lookup lookup = new Lookup();
        lookup.ores.put(A, Set.of("ingotIron"));
        lookup.ores.put(B, Set.of("ingotIron", "ingotSteel"));
        lookup.ores.put(C, Set.of("dustIron"));
        lookup.ores.put(D, Set.of("ingotGold"));
        lookup.recipes.put(A, Set.of("recipe:iron_a"));
        lookup.recipes.put(B, Set.of("recipe:iron_a"));
        lookup.recipes.put(C, Set.of("recipe:iron_c"));
        MatchDecision ore = ItemMatchPolicy.match(A, B, MatchMode.ORE_EQUIVALENT, lookup);
        assertTrue(ore.matched());
        assertEquals("ore", ore.basis());
        assertFalse(ore.evidenceMissing());
        assertFalse(ore.executionAllowed());
        assertFalse(ore.executionAllowed(MatchMode.ORE_EQUIVALENT));
        assertFalse(ItemMatchPolicy.match(A, C, MatchMode.ORE_EQUIVALENT, lookup).matched());
        assertFalse(ItemMatchPolicy.match(A, D, MatchMode.ORE_EQUIVALENT, lookup).matched());
        MatchDecision recipe = ItemMatchPolicy.match(A, B, MatchMode.RECIPE_EQUIVALENT, lookup);
        assertTrue(recipe.matched());
        assertFalse(recipe.executionAllowed());
        assertFalse(ItemMatchPolicy.match(A, C, MatchMode.RECIPE_EQUIVALENT, lookup).matched());
        MatchDecision viaOre = ItemMatchPolicy.match(A,
                ItemKey.of("minecraft:iron_ingot", 1, "L2;"), MatchMode.RECIPE_EQUIVALENT, lookup);
        assertFalse(viaOre.matched());
        lookup.recipeGroups(A);
        lookup.recipes.put(D, Set.of("recipe:iron_a"));
        lookup.ores.put(D, Set.of());
        MatchDecision cross = ItemMatchPolicy.match(A, D, MatchMode.RECIPE_EQUIVALENT, lookup);
        assertTrue(cross.matched());
        assertEquals("recipe", cross.basis());
    }

    @Test
    void recipeModeShortCircuitsExactEqualityWithoutCallingLookup() {
        MatchDecision decision = ItemMatchPolicy.match(A, ItemKey.of("minecraft:iron_ingot", 0, ""),
                MatchMode.RECIPE_EQUIVALENT, null);
        assertTrue(decision.matched());
        assertEquals("exact", decision.basis());
        assertFalse(decision.evidenceMissing());
        assertTrue(decision.executionAllowed());
    }

    @Test
    void missingNullThrowingOrMalformedEvidenceNeverMatchesAndIsFlagged() {
        for (MatchMode mode : Set.of(MatchMode.RECIPE_EQUIVALENT, MatchMode.ORE_EQUIVALENT)) {
            MatchDecision missing = ItemMatchPolicy.match(A, B, mode, null);
            assertFalse(missing.matched());
            assertTrue(missing.evidenceMissing());
            Lookup failingOre = new Lookup();
            failingOre.failOre = true;
            MatchDecision error = ItemMatchPolicy.match(A, B, mode, failingOre);
            assertFalse(error.matched());
            assertTrue(error.evidenceMissing());
            Lookup nullOre = new Lookup();
            nullOre.nullOre = true;
            assertTrue(ItemMatchPolicy.match(A, B, mode, nullOre).evidenceMissing());
            Lookup failingRecipe = new Lookup();
            failingRecipe.failRecipe = true;
            assertFalse(ItemMatchPolicy.match(A, B, mode, failingRecipe).matched());
            if (mode == MatchMode.RECIPE_EQUIVALENT) {
                assertTrue(ItemMatchPolicy.match(A, B, mode, failingRecipe).evidenceMissing());
            }
            Lookup badEntry = new Lookup();
            java.util.HashSet<String> withNull = new java.util.HashSet<>();
            withNull.add(null);
            badEntry.ores.put(A, withNull);
            assertTrue(ItemMatchPolicy.match(A, B, mode, badEntry).evidenceMissing());
        }
        Lookup empty = new Lookup();
        MatchDecision noEvidenceButPresent = ItemMatchPolicy.match(A, B, MatchMode.ORE_EQUIVALENT, empty);
        assertFalse(noEvidenceButPresent.matched());
        assertFalse(noEvidenceButPresent.evidenceMissing());
        assertEquals("none", noEvidenceButPresent.basis());
    }

    @Test
    void onlyExactModeIsExecutableAndMatchingIsSymmetric() {
        for (MatchMode mode : MatchMode.values()) {
            assertEquals(mode == MatchMode.EXACT, ItemMatchPolicy.executionAllowed(mode));
        }
        assertFalse(ItemMatchPolicy.executionAllowed(null));
        Lookup lookup = new Lookup();
        lookup.ores.put(A, Set.of("x"));
        lookup.ores.put(B, Set.of("x"));
        for (MatchMode mode : List.of(MatchMode.EXACT, MatchMode.RECIPE_EQUIVALENT, MatchMode.ORE_EQUIVALENT)) {
            assertEquals(ItemMatchPolicy.match(A, B, mode, lookup), ItemMatchPolicy.match(B, A, mode, lookup));
        }
    }
}
