package com.gtnhrts.production.recipe;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static com.gtnhrts.production.recipe.PinnedRecipeSpec.encodeIndexedChoice;
import static org.junit.jupiter.api.Assertions.*;

class StockOnlyPatternTest {
    private static final ItemKey PART = ItemKey.of("test:part");
    private static final ItemKey OTHER = ItemKey.of("test:other");
    private static final ItemKey PLATE = ItemKey.of("test:plate");
    private static final ItemKey INGOT = ItemKey.of("test:ingot");
    private static final RecipeStep ASSEMBLE = craft("assemble", PART, consumed(PLATE, 2));
    private static final RecipeStep USE = craft("use", OTHER, consumed(PLATE, 1));
    private static final RecipeStep MAKE = craft("make", PLATE, consumed(INGOT, 1));
    private static final IRecipeSource SOURCE = key -> List.of(ASSEMBLE, USE, MAKE).stream()
            .filter(recipe -> recipe.primaryOutput.equals(key)).toList();
    private static final String BUILD = encodeIndexedChoice(ASSEMBLE);
    private static final String PRESS = encodeIndexedChoice(MAKE);
    private static final Map<ItemKey, Integer> STOCK = Map.of(PLATE, 25, INGOT, 200);
    @TempDir Path folder;

    private static RecipeStep craft(String id, ItemKey output, IngredientSpec... inputs) {
        return new RecipeStep(id, RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 1,
                List.of(inputs), List.of(), false, output, 1, List.of());
    }

    private ProductionQueue load() {
        var queue = new ProductionQueue();
        queue.useSuccessfulRecipeWorld(folder.resolve("world.json").toFile());
        return queue;
    }

    private ProductionQueue setup() {
        var queue = load();
        assertTrue(queue.savePatterns(Map.of(PART, BUILD, PLATE, PRESS, OTHER, encodeIndexedChoice(USE))));
        queue.addOrIncrement(PART, null, 40);
        return queue;
    }

    private static ProductionPlan plan(ProductionQueue queue, ProductionQueue.QueueEntry row) {
        return ProductionPlanner.plan(row.target, row.getCount(), true, STOCK, List.of(), SOURCE,
                queue.getEffectivePinnedRecipes(row));
    }

    @Test
    void partialOrderUsesRealInputsAndOnlySubmitsTheFeasibleCount() {
        var queue = setup();
        var row = queue.getSelectedEntry();
        assertTrue(plan(queue, row).success);
        row.setRoutePin(PLATE, PRESS);
        row.setStockOnly(PLATE, true);
        assertFalse(row.hasRoutePin(PLATE));
        for (boolean strict : List.of(false, true)) {
            queue.setRequirePatterns(strict);
            var failed = plan(queue, row);
            assertFalse(failed.success);
            assertNotNull(failed.rootTree, failed.summary);
            var plate = failed.rootTree.children.get(0);
            assertNull(plate.recipe);
            assertTrue(plate.missing);
            assertEquals(25, plate.fromStockCount);
            assertEquals(80, plate.requiredCount);
            int amount = ProductionPlanner.smallerOrder(40, n -> plan(queue, row.previewWithCount(n)).success,
                    () -> false);
            assertEquals(12, amount);
            var order = row.previewWithCount(amount);
            assertEquals(40, row.getCount());
            assertEquals(12, order.getCount());
            assertEquals(1, plan(queue, order).stages.size());
            assertEquals(24, plan(queue, order).rootTree.children.get(0).fromStockCount);
            assertEquals(1, queue.size());
            assertFalse(plan(queue, row.previewWithCount(13)).success);
        }
        row.setStockOnly(PLATE, false);
        assertTrue(plan(queue, row).success);
        row.setStockOnly(PLATE, true);
        row.setRoutePin(PLATE, PRESS);
        assertTrue(plan(queue, row).success, "Choosing a method again cancels the stock-only override");
    }

    @Test
    void cannotOfferAnyQuantityWhenAnEssentialStationIsMissingOrTheCalculationWasCancelled() {
        var absent = new RecipeStep("press", RecipeStep.Kind.GT_MACHINE, "missing", 2, -1, 1,
                List.of(consumed(INGOT, 1)), List.of(), false, PART, 1, List.of());
        assertEquals(0, ProductionPlanner.smallerOrder(40,
                n -> ProductionPlanner.plan(PART, n, STOCK, List.of(), key -> key.equals(PART)
                        ? List.of(absent) : List.of()).success, () -> false));
        assertEquals(0, ProductionPlanner.smallerOrder(40, n -> fail("cancelled"), () -> true));
        assertEquals(0, ProductionPlanner.smallerOrder(1, n -> fail("already failed"), () -> false));
        assertEquals(39, ProductionPlanner.smallerOrder(40, n -> n < 40, () -> false));
        assertEquals(1, ProductionPlanner.smallerOrder(2, n -> n == 1, () -> false));
    }

    @Test
    void defaultSaveKeepsIndependentPatternAndOnlyRestrictsTheProductAcrossReloads() {
        var queue = setup();
        var row = queue.getSelectedEntry();
        row.setStockOnly(PLATE, true);
        row.setStockOnly(INGOT, true);
        var root = plan(queue, row).rootTree;
        assertEquals(Map.of(PLATE, PRESS), queue.stockOnlyDeletions(row, root));
        assertEquals(1, queue.saveTreePatterns(row, root, PART, null));
        assertEquals(PRESS, queue.patternFor(PLATE));
        assertEquals(Set.of(PLATE.canonicalKey()), PinnedRecipeSpec.stockOnlyInputs(queue.patternFor(PART)));
        assertTrue(queue.stockOnlyDeletions(row, root).isEmpty());
        assertEquals(1, queue.saveTreePatterns(row, plan(queue, row).rootTree, PART, null));
        var restored = load();
        var order = new ProductionQueue.QueueEntry(PART, null, 40);
        assertTrue(ProductionQueue.stockOnly(restored.getEffectivePinnedRecipes(PART, 40), PLATE));
        assertFalse(plan(restored, order).success);
        assertTrue(plan(restored, new ProductionQueue.QueueEntry(OTHER, null, 40)).success);
        order.setStockOnly(PLATE, false);
        var allowed = plan(restored, order);
        assertTrue(allowed.success, allowed.summary);
        assertEquals(1, restored.saveTreePatterns(order, allowed.rootTree, PART, null));
        assertTrue(PinnedRecipeSpec.stockOnlyInputs(restored.patternFor(PART)).isEmpty());
        assertTrue(plan(load(), new ProductionQueue.QueueEntry(PART, null, 40)).success);
    }

    @Test
    void deleteRequiresExactSnapshotAndPreservesOtherRecipesAndTheNeiFavorite() {
        var queue = setup();
        var alt = encodeIndexedChoice(craft("fold", PLATE, consumed(INGOT, 2)));
        assertTrue(queue.saveEditedPattern(PLATE, alt, null));
        assertTrue(queue.saveEditedPattern(PLATE, PRESS, null));
        queue.replaceNeiFavorites(Map.of(PLATE.canonicalKey(), PRESS));
        var order = queue.getSelectedEntry();
        order.setStockOnly(PLATE, true);
        var root = plan(queue, order).rootTree;
        var reviewed = queue.stockOnlyDeletions(order, root);
        assertEquals(Map.of(PLATE, PRESS), reviewed);
        assertEquals(0, queue.saveTreePatterns(order, root, PART, null, Map.of(PLATE, alt)));
        assertEquals(BUILD, queue.patternFor(PART));
        assertEquals(PRESS, queue.patternFor(PLATE));
        assertEquals(1, queue.saveTreePatterns(order, root, PART, null, reviewed));
        var restored = load();
        assertEquals(alt, restored.patternFor(PLATE));
        assertEquals(PRESS, restored.neiFavorites().get(PLATE.canonicalKey()));
        assertTrue(restored.patternChoices().stream().noneMatch(p -> PRESS.equals(p.pin())));
        assertTrue(ProductionQueue.stockOnly(restored.getEffectivePinnedRecipes(PART, 40), PLATE));
    }

    @Test
    void staleReviewAfterAChangeToTheSharedPatternCannotDeleteOrOverwriteAnything() {
        var queue = setup();
        var order = queue.getSelectedEntry();
        order.setStockOnly(PLATE, true);
        var root = plan(queue, order).rootTree;
        var reviewed = queue.stockOnlyDeletions(order, root);
        String changed = encodeIndexedChoice(craft("other", PLATE, consumed(INGOT, 3)));
        assertTrue(queue.savePattern(PLATE, changed));
        assertEquals(0, queue.saveTreePatterns(order, root, PART, null, reviewed));
        assertEquals(changed, load().patternFor(PLATE));
        assertEquals(BUILD, load().patternFor(PART));
    }

    @Test
    void queueFileKeepsUnsavedStockRulesWithoutChangingSharedLibrary() {
        var queue = load();
        var file = folder.resolve("orders.json").toFile();
        queue.useQueueWorld(file);
        queue.addNewEntryWithPinnedRecipe(PART, null, 40, BUILD);
        queue.getSelectedEntry().setStockOnly(PLATE, true);
        queue.flushQueue();
        var restored = load();
        restored.useQueueWorld(file);
        assertEquals(1, restored.size());
        assertFalse(plan(restored, restored.getSelectedEntry()).success);
        assertTrue(restored.patternChoices().isEmpty());
        restored.getSelectedEntry().setStockOnly(PLATE, false);
        assertTrue(plan(restored, restored.getSelectedEntry()).success);
    }

    @Test
    void pausedPatternSurvivesReloadBlocksAutomaticFallbackAndResumesWithoutReentry() {
        var queue = setup();
        var before = queue.patternChoices().stream().filter(p -> p.pin().equals(PRESS)).findFirst().orElseThrow();
        assertTrue(queue.setPatternPaused(before, true));
        assertFalse(queue.setPatternPaused(before, false), "A stale context menu cannot change a different revision");
        assertNull(queue.patternFor(PLATE));
        assertTrue(queue.isPatternPaused(PLATE));
        var current = load();
        assertFalse(plan(current, new ProductionQueue.QueueEntry(PART, null, 40)).success);
        var smaller = new ProductionQueue.QueueEntry(PART, null, 12);
        assertTrue(plan(current, smaller).success);
        assertFalse(plan(current, new ProductionQueue.QueueEntry(OTHER, null, 26)).success);
        var snapshot = current.getEffectivePinnedRecipes(smaller);
        var paused = current.patternChoices().stream().filter(ProductionQueue.Pattern::paused).findFirst().orElseThrow();
        assertEquals(PRESS, paused.pin());
        assertTrue(current.setPatternPaused(paused, false));
        assertFalse(ProductionQueue.stockOnly(current.planningPins(snapshot), PLATE));
        assertTrue(plan(load(), new ProductionQueue.QueueEntry(PART, null, 40)).success);
    }

    @Test
    void pausedNeiPatternOnlyFollowsTheSameFavorite() {
        var queue = load();
        queue.replaceNeiFavorites(Map.of(PLATE.canonicalKey(), PRESS));
        var favorite = queue.patternChoices().get(0);
        assertTrue(favorite.fromNei());
        assertTrue(queue.setPatternPaused(favorite, true));
        queue.replaceNeiFavorites(Map.of(PLATE.canonicalKey(), PRESS, PART.canonicalKey(), BUILD));
        assertTrue(load().isPatternPaused(PLATE));
        queue.replaceNeiFavorites(Map.of(PART.canonicalKey(), BUILD));
        queue.replaceNeiFavorites(Map.of(PART.canonicalKey(), BUILD, PLATE.canonicalKey(), PRESS));
        assertFalse(load().isPatternPaused(PLATE));
    }
}
