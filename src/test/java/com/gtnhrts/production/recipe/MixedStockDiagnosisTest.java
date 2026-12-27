package com.gtnhrts.production.recipe;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

class MixedStockDiagnosisTest {
    private static final ItemKey TARGET = ItemKey.of("test:assembly");
    private static final ItemKey A = ItemKey.of("test:part_a");
    private static final ItemKey B = ItemKey.of("test:part_b");
    private static final ItemKey C = ItemKey.of("test:connector");
    private static final ItemKey BLANK = ItemKey.of("test:blank");

    private static RecipeStep craft(String id, ItemKey output, IngredientSpec... inputs) {
        return new RecipeStep(id, RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(inputs), List.of(), false, output, 1, List.of());
    }

    private static Map<ItemKey, RecipeTreeNode> diagnose(Map<ItemKey, Integer> stock, Map<String, String> pins,
                                                         List<RecipeStep> bRecipes) {
        var assembly = craft("assemble", TARGET, IngredientSpec.consumedAny(List.of(A, B), 2, "Part"), consumed(C, 1));
        var recipes = Map.of(TARGET, List.of(assembly), B, bRecipes);
        IRecipeSource source = key -> recipes.getOrDefault(key, List.of());
        var plan = ProductionPlanner.plan(TARGET, 1, true, stock, List.of(), source, pins, null, null);

        assertFalse(plan.success);
        assertEquals(1, plan.missing.size(), plan.summary);
        assertEquals(C, plan.missing.get(0).item, plan.summary);
        assertEquals(1, plan.missing.get(0).missingCount);
        // A cold client may exhaust the interactive preview budget while loading recipe classes.
        // Keep the real order's shortage assertion above and give the breakdown its own deterministic budget.
        var search = new RecipeSearch(stock, List.of(), source, pins, null, null, () -> false);
        var tree = search.buildDiagnosticTree(TARGET, 1, 1, 5_000L);
        var inputs = tree.children.stream().collect(Collectors.toMap(node -> node.item, node -> node));
        assertEquals(Set.of(A, B, C), inputs.keySet(), plan.summary);
        assertTrue(inputs.get(C).missing);
        return inputs;
    }

    private static void assertOneFromStock(RecipeTreeNode node) {
        assertNotNull(node);
        assertEquals(1, node.requiredCount);
        assertEquals(1, node.fromStockCount);
        assertEquals(0, node.fromEarlierStages);
        assertFalse(node.missing);
        assertNull(node.recipe);
    }

    @Test
    void showsEachStockedSubstituteSeparatelyWhenAnIndependentInputIsMissing() {
        var inputs = diagnose(Map.of(A, 1, B, 1), Map.of(), List.of());
        assertOneFromStock(inputs.get(A));
        assertOneFromStock(inputs.get(B));
    }

    @Test
    void makesOnlyTheOutstandingPartWithThePinnedAlternative() {
        var makeB = craft("make-b", B, consumed(BLANK, 1));
        var pins = Map.of(B.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(makeB));
        var inputs = diagnose(Map.of(A, 1, BLANK, 1), pins, List.of(makeB));

        assertOneFromStock(inputs.get(A));
        var made = inputs.get(B);
        assertNotNull(made);
        assertEquals(1, made.requiredCount);
        assertEquals(0, made.fromStockCount);
        assertEquals(1, made.craftedCount, () -> made.item + " " + made.statusNote + " earlier=" + made.fromEarlierStages
                + ", missing=" + made.missing + ", recipe=" + made.recipe + ", unverified=" + made.hasUnverifiedBranch);
        assertNotNull(made.recipe);
        assertEquals(makeB.recipeId, made.recipe.recipeId);
        assertEquals(1, made.children.size());
        assertEquals(BLANK, made.children.get(0).item);
        assertOneFromStock(made.children.get(0));
    }
}
