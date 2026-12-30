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

    @Test void capacityUsesWholeBatchesSharedIngotsAndOnlyFreeStock() {
        var press = new RecipeStep("three", RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 1,
                List.of(consumed(INGOT, 2)), List.of(), false, PLATE, 3, List.of());
        var finish = craft("part", PART, consumed(PLATE, 2), consumed(INGOT, 1));
        IRecipeSource source = key -> key.equals(PART) ? List.of(finish) : key.equals(PLATE) ? List.of(press) : List.of();
        var pins = Map.of(PART.canonicalKey(), encodeIndexedChoice(finish), PLATE.canonicalKey(), encodeIndexedChoice(press));
        var free = new java.util.LinkedHashMap<>(Map.of(INGOT, 15, PLATE, 1, PART, 64));
        ProductionQueue.deductBaseResources(free, Map.of(INGOT, 4));
        var failed = ProductionPlanner.plan(PART, 8, true, free, List.of(), source, pins);
        assertTrue(failed.materialShortage(), failed.availabilitySummary());
        assertEquals(5, ProductionPlanner.smallerOrder(failed, List.of(), source, pins, null, null, Map.of(), () -> false));
        assertEquals(7, failed.missing.stream().filter(g -> g.item.equals(INGOT)).mapToInt(g -> g.missingCount).sum());
        assertFalse(failed.awaitingStock("unverified").materialShortage());
        assertEquals(8, failed.targetCount);
        assertEquals(11, free.get(INGOT));
    }

    @Test void splitOrderDoesNotChargeEarlierByproductsOrReservedToolsTwice() {
        var root = new RecipeTreeNode(PART, 1, 0, 1, ASSEMBLE, null, 1, false, false, "",
                List.of(RecipeTreeNode.allocated(PLATE, 4, 3, false),
                        RecipeTreeNode.missingLeaf(PLATE, 6, 1, false, "").withAllocatedInputs(6, 3, 2)));
        assertEquals(3, ProductionQueue.childDemand(root, PLATE));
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
    void onlyTurningOffStockForcesNewIngotsAndRepeatedSelectionsKeepTheToggle() {
        var wire = ItemKey.of("test:wire");
        var alloy = ItemKey.of("test:blue_alloy");
        var silver = ItemKey.of("test:silver_dust");
        var blue = ItemKey.of("test:blue_dust");
        var draw = craft("draw", wire, consumed(alloy, 2));
        var mix = craft("mix", alloy, consumed(silver, 1), consumed(blue, 4));
        IRecipeSource source = key -> List.of(draw, mix).stream().filter(r -> r.primaryOutput.equals(key)).toList();
        var queue = load();
        var row = new ProductionQueue.QueueEntry(wire, null, 1, encodeIndexedChoice(draw));
        var pin = encodeIndexedChoice(mix);
        var stock = Map.of(alloy, 64, silver, 2320, blue, 256);
        assertTrue(ProductionQueue.useStock(queue.getEffectivePinnedRecipes(row), alloy));
        row.selectRecipe(alloy, pin);
        var existing = queue.getEffectivePinnedRecipes(row);
        assertTrue(ProductionQueue.useStock(existing, alloy));
        assertEquals(pin, ProductionQueue.lookupPinnedValue(existing, alloy));
        assertEquals(Map.of(alloy, 2),
                ProductionPlanner.plan(wire, 1, true, stock, List.of(), source, existing).baseResourcesUsed);
        row.setUseStock(alloy, false);
        row.selectRecipe(alloy, "other");
        assertFalse(ProductionQueue.useStock(queue.getEffectivePinnedRecipes(row), alloy));
        row.selectRecipe(alloy, pin);
        var pins = queue.getEffectivePinnedRecipes(row);
        assertFalse(ProductionQueue.useStock(pins, alloy));
        var result = ProductionPlanner.plan(wire, 1, true, stock, List.of(), source, pins);
        assertTrue(result.success, result.summary);
        assertEquals(2, result.stages.size());
        assertEquals(2, result.stages.get(0).batches);
        assertTrue(result.stages.get(1).dependsOn.contains(result.stages.get(0).stageIndex));
        assertEquals(Map.of(silver, 2, blue, 8), result.baseResourcesUsed);
        assertEquals(stock, result.initialStockSnapshot);
        var ingots = result.rootTree.children.get(0);
        assertEquals(0, ingots.fromStockCount);
        assertEquals(2, ingots.children.size());
        // 订单恢复后可以接着用已收的中间产物。手选配方仍锁定，多余旧库存不能补缺。
        var resumed = ProductionPlanner.planWithPreview(wire, 1, true, stock, List.of(), source, pins,
                null, null, null, () -> false, Map.of(alloy, 1));
        assertTrue(resumed.success, resumed.summary);
        assertEquals(Map.of(alloy, 1, silver, 1, blue, 4), resumed.baseResourcesUsed);
        var ready = ProductionPlanner.planWithPreview(wire, 1, true, stock, List.of(), source, pins,
                null, null, null, () -> false, Map.of(alloy, 2));
        assertEquals(1, ready.stages.size());
        assertFalse(ProductionQueue.useStock(pins, alloy));
        row.setUseStock(alloy, true);
        pins = queue.getEffectivePinnedRecipes(row);
        assertTrue(ProductionQueue.useStock(pins, alloy));
        assertEquals(pin, ProductionQueue.lookupPinnedValue(pins, alloy));
        var enough = ProductionPlanner.plan(wire, 1, true, stock, List.of(), source, pins);
        assertEquals(Map.of(alloy, 2), enough.baseResourcesUsed);
        var partial = ProductionPlanner.plan(wire, 1, true, Map.of(alloy, 1, silver, 1, blue, 4), List.of(), source, pins);
        assertTrue(partial.success, partial.summary);
        assertEquals(Map.of(alloy, 1, silver, 1, blue, 4), partial.baseResourcesUsed);
        row.selectRecipe(alloy, pin);
        assertTrue(ProductionQueue.useStock(queue.getEffectivePinnedRecipes(row), alloy));
    }

    @Test
    void titaniumOrderUsesStockAcrossNeiEditsReplanningAndReload() {
        var queue = load();
        var file = folder.resolve("titanium.json").toFile();
        queue.useQueueWorld(file);
        queue.addNewEntryWithPinnedRecipe(OTHER, null, 640, encodeIndexedChoice(USE));
        var row = queue.getSelectedEntry();
        var available = Map.of(PLATE, 128, INGOT, 640);
        // First selection must preserve the untouched default, then exercise both explicit toggles.
        for (int edit = 0; edit < 3; edit++) {
            boolean useStock = edit != 1;
            if (edit != 0) row.setUseStock(PLATE, useStock);
            queue.beginRecipeResolution(row, PLATE, null);
            queue.pinRecipeResolution(PLATE, PLATE, PRESS, null);
            queue.clearPendingResolution();
            var pins = queue.getEffectivePinnedRecipes(row);
            assertEquals(useStock, ProductionQueue.useStock(pins, PLATE));
            assertEquals(PRESS, ProductionQueue.lookupPinnedValue(pins, PLATE));
            var result = ProductionPlanner.plan(OTHER, 640, true, available, List.of(), SOURCE, pins);
            assertTrue(result.success, result.summary);
            assertEquals(useStock ? Map.of(PLATE, 128, INGOT, 512) : Map.of(INGOT, 640), result.baseResourcesUsed);
        }
        queue.flushQueue();
        var restored = load();
        restored.useQueueWorld(file);
        var pins = restored.getEffectivePinnedRecipes(restored.getSelectedEntry());
        assertTrue(ProductionQueue.useStock(pins, PLATE));
        assertEquals(PRESS, ProductionQueue.lookupPinnedValue(pins, PLATE));
    }

    @Test
    void missingWireDoesNotHideTheChosenPistonRecipeOrItsMissingMaterials() {
        var device = ItemKey.of("test:device");
        var piston = ItemKey.of("test:hv_piston");
        var motor = ItemKey.of("test:hv_motor");
        var wire = ItemKey.of("test:kanthal_wire");
        var assemble = craft("device", device, consumed(wire, 4), consumed(piston, 1));
        var pistonRecipe = craft("piston", piston, consumed(motor, 1), consumed(PLATE, 3));
        IRecipeSource source = key -> List.of(assemble, pistonRecipe).stream()
                .filter(r -> r.primaryOutput.equals(key)).toList();
        var queue = load();
        queue.setRequirePatterns(true);
        var row = new ProductionQueue.QueueEntry(device, null, 1, encodeIndexedChoice(assemble));
        row.selectRecipe(piston, encodeIndexedChoice(pistonRecipe));
        var result = ProductionPlanner.plan(device, 1, true, Map.of(), List.of(), source,
                queue.getEffectivePinnedRecipes(row));
        assertFalse(result.success);
        var node = result.rootTree.children.stream().filter(n -> n.item.equals(piston)).findFirst().orElseThrow();
        assertNotNull(node.recipe);
        assertEquals(List.of(motor, PLATE), node.children.stream().map(n -> n.item).toList());
        assertTrue(node.children.stream().allMatch(n -> n.missing));
    }

    @Test
    void freshInputsSurviveQueuingAndSaveWithoutChangingOtherOrdersOrOldPins() {
        var queue = setup();
        var draft = new ProductionQueue.QueueEntry(PART, null, 1);
        draft.setRoutePin(PLATE, PRESS);
        assertEquals(Map.of(PLATE, 2), plan(queue, draft).baseResourcesUsed);
        draft.setUseStock(PLATE, false);
        assertEquals(Map.of(INGOT, 2), plan(queue, draft).baseResourcesUsed);
        assertEquals(Map.of(INGOT, 6), plan(queue, draft.previewWithCount(3)).baseResourcesUsed);
        var file = folder.resolve("queued.json").toFile();
        queue.useQueueWorld(file);
        assertEquals(0, queue.enqueueDraft(draft));
        assertEquals(-1, queue.enqueueDraft(draft));
        queue.flushQueue();
        var restored = load();
        restored.useQueueWorld(file);
        var row = restored.getSelectedEntry();
        assertEquals(Map.of(INGOT, 2), plan(restored, row).baseResourcesUsed);
        assertTrue(restored.saveTreePatterns(row, plan(restored, row).rootTree, PART, null) > 0);
        assertEquals(Map.of(INGOT, 2), plan(restored, row).baseResourcesUsed);
        assertEquals(Map.of(PLATE, 2), plan(restored, new ProductionQueue.QueueEntry(PART, null, 1)).baseResourcesUsed);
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
