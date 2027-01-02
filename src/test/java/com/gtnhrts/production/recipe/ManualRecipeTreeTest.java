package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static com.gtnhrts.production.recipe.PinnedRecipeSpec.encodeIndexedChoice;
import static org.junit.jupiter.api.Assertions.*;

class ManualRecipeTreeTest {
    private static final ItemKey MACHINE = ItemKey.of("test:machine");
    private static final ItemKey PLATE = ItemKey.of("test:plate");
    private static final ItemKey INGOT = ItemKey.of("test:ingot");
    private static final RecipeStep ASSEMBLE = craft("assemble", MACHINE, consumed(PLATE, 2));
    private static final RecipeStep PRESS = craft("press", PLATE, consumed(INGOT, 1));
    private static final RecipeStep DIRECT = craft("direct", MACHINE, consumed(INGOT, 1));
    private static final IRecipeSource RECIPES = recipes(ASSEMBLE, PRESS, DIRECT);
    private final ProductionQueue queue = new ProductionQueue();

    @org.junit.jupiter.api.BeforeEach
    void requireExplicitRecipes() {
        queue.setRequirePatterns(true);
    }

    private static RecipeStep craft(String id, ItemKey output, IngredientSpec... inputs) {
        return new RecipeStep(id, RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 1,
                List.of(inputs), List.of(), false, output, 1, List.of());
    }

    private static IRecipeSource recipes(RecipeStep... all) {
        return key -> java.util.Arrays.stream(all).filter(step -> step.primaryOutput.equals(key)).toList();
    }

    @Test void savedChestAndChangedComponentAreUsedByANewOrderAfterReload(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        var file = dir.resolve("world.json").toFile();
        queue.useSuccessfulRecipeWorld(file);
        var chest = ItemKey.of("minecraft:chest");
        var table = craft("chest-grid", chest, consumed(INGOT, 8));
        String id = "gt.recipe.assembler";
        var assembler = new RecipeStep("chest-machine", RecipeStep.Kind.GT_MACHINE, id, 1, -1, 16,
                List.of(consumed(PLATE, 4)), List.of(), false, chest, 1, List.of());
        var stations = List.of(WorldStation.gtMachine(new BlockPos3(3, 64, 5), id, "Basic Assembler", 1, 123, -1));
        var source = recipes(table, assembler, PRESS);
        assertTrue(queue.savePattern(chest, encodeIndexedChoice(table)));
        var row = new ProductionQueue.QueueEntry(chest, null, 1);
        var stock = Map.of(INGOT, 64);
        queue.selectTreeRecipe(row, chest, PinnedRecipeSpec.encodeMenuChoice(assembler, null, stock));
        queue.selectTreeRecipe(row, PLATE, PinnedRecipeSpec.encodeMenuChoice(PRESS, null, stock));

        var fresh = new ProductionQueue();
        fresh.setRequirePatterns(true);
        fresh.useSuccessfulRecipeWorld(file);
        fresh.addOrIncrement(chest, null, 2);
        fresh.replanAll(stock, stations, source);
        var plan = fresh.getEntries().get(0).getLastPlan();
        assertTrue(plan.success, plan.summary);
        assertEquals(id, plan.rootTree.recipe.machineId);
        assertEquals(PRESS.recipeId, plan.rootTree.children.get(0).recipe.recipeId);
        assertEquals(8, plan.baseResourcesUsed.get(INGOT));
    }

    @Test void visibleAssemblerCardWinsOverSavedHopperWorkbenchForDraftAndQueue() {
        var hopper = ItemKey.of("minecraft:hopper");
        var box = ItemKey.of("minecraft:chest");
        var workbench = craft("cheap-hopper", hopper, consumed(INGOT, 1));
        String id = "gt.recipe.assembler";
        var assembler = new RecipeStep("assembler-hopper", RecipeStep.Kind.GT_MACHINE, id, 1, -1, 16,
                List.of(consumed(PLATE, 5), consumed(box, 1)), List.of(), false, hopper, 1, List.of());
        var stations = List.of(WorldStation.gtMachine(new BlockPos3(3, 64, 5), id, "Basic Assembler", 1, 123, -1));
        var stock = Map.of(PLATE, 10, box, 2, INGOT, 64);
        var source = recipes(workbench, assembler);
        var chosen = PinnedRecipeSpec.encodeWithFocusedInputs(assembler, List.of(
                PinnedRecipeSpec.SlotInput.single(PLATE, 5), PinnedRecipeSpec.SlotInput.single(box, 1)));
        assertNotNull(chosen);
        queue.replaceNeiFavorites(Map.of(hopper.canonicalKey(), encodeIndexedChoice(workbench)));
        var draft = new ProductionQueue.QueueEntry(hopper, null, 1, chosen);
        for (var row : List.of(draft, draft.previewWithCount(2))) {
            var plan = ProductionPlanner.plan(hopper, row.getCount(), true, stock, stations, source,
                    queue.getEffectivePinnedRecipes(row));
            assertTrue(plan.success, plan.summary);
            assertEquals(id, plan.rootTree.recipe.machineId);
            assertEquals(row.getCount() * 5, plan.baseResourcesUsed.get(PLATE));
        }
        draft.setCount(2);
        queue.enqueueDraft(draft);
        queue.replanAll(stock, stations, source);
        var order = queue.getSelectedEntry();
        assertEquals(id, order.getLastPlan().rootTree.recipe.machineId);
        assertEquals(id, order.getLastPlan().stages.get(0).recipe.machineId);
        var other = new ProductionQueue.QueueEntry(hopper, null, 1);
        assertEquals(encodeIndexedChoice(workbench), queue.getEffectivePinnedRecipes(other).get(hopper.canonicalKey()));
    }

    @Test
    void policyAppliesToBothPreviewAndExistingOrdersWithoutChangingRecipePriority() {
        var orders = new ProductionQueue();
        assertFalse(orders.requiresPatterns());
        orders.addOrIncrement(MACHINE, null, 1);
        var order = orders.getSelectedEntry();
        var stock = Map.of(INGOT, 3);
        String machine = encodeIndexedChoice(ASSEMBLE);
        String plate = encodeIndexedChoice(PRESS);
        String manual = encodeIndexedChoice(DIRECT);
        orders.replaceNeiFavorites(Map.of(MACHINE.canonicalKey(), machine));
        orders.replanAll(stock, List.of(), RECIPES);
        assertTrue(order.getLastPlan().success);
        assertEquals(ASSEMBLE.recipeId, order.getLastPlan().rootTree.recipe.recipeId, "Do not choose the cheaper direct recipe");
        assertEquals(PRESS.recipeId, order.getLastPlan().rootTree.children.get(0).recipe.recipeId);
        var before = orders.getEffectivePinnedRecipes(MACHINE, 1);
        long revision = orders.manualPinsRevision();
        orders.setRequirePatterns(true);
        assertTrue(orders.manualPinsRevision() > revision);
        assertNull(order.getLastPlan());
        var after = orders.getEffectivePinnedRecipes(MACHINE, 1);
        assertNotEquals(before, after);
        assertEquals(after, orders.getEffectivePinnedRecipes(order));
        assertEquals(after, orders.planningPins(before));
        var preview = ProductionPlanner.plan(MACHINE, 1, true, stock, List.of(), RECIPES, after);
        assertFalse(preview.success);
        assertTrue(preview.missing.get(0).missingPattern());
        assertTrue(preview.hasMissingPattern());
        assertTrue(ProductionPlanner.waitingForSelection(MACHINE, 1, 1, Map.of()).hasMissingPattern());
        assertEquals(PLATE, preview.missing.get(0).item);
        orders.replanAll(stock, List.of(), RECIPES);
        assertFalse(order.getLastPlan().success);
        assertTrue(order.getLastPlan().missing.get(0).missingPattern());
        order.setRoutePin(PLATE, plate);
        orders.replanAll(stock, List.of(), RECIPES);
        assertTrue(order.getLastPlan().success);
        assertNull(orders.patternFor(PLATE));
        order.setRoutePin(MACHINE, manual);
        for (boolean strict : List.of(true, false)) {
            orders.setRequirePatterns(strict);
            orders.replanAll(stock, List.of(), RECIPES);
            assertEquals(DIRECT.recipeId, order.getLastPlan().rootTree.recipe.recipeId);
            assertEquals(machine, orders.patternFor(MACHINE));
        }
        assertEquals(before, orders.planningPins(after));
        order.setRoutePin(MACHINE, null);
        orders.setRequirePatterns(true);
        order.setRoutePin(PLATE, null);
        orders.replaceNeiFavorites(Map.of());
        orders.replanAll(stock, List.of(), RECIPES);
        assertFalse(order.getLastPlan().success);
        assertNull(order.getLastPlan().rootTree.recipe);
        orders.replanAll(Map.of(PLATE, 2), List.of(), RECIPES);
        assertFalse(order.getLastPlan().success, "Stocked ingredients do not authorize an unselected root");
        order.setRoutePin(MACHINE, machine);
        orders.replanAll(Map.of(PLATE, 2), List.of(), RECIPES);
        assertTrue(order.getLastPlan().success);
        assertTrue(orders.patterns().isEmpty());
    }

    @Test
    void editingTheTreeDoesNotForceAnOrderIntoStrictMode() {
        var orders = new ProductionQueue();
        orders.addManualTreeEntry(MACHINE, null, 1, encodeIndexedChoice(ASSEMBLE));
        var entry = orders.getSelectedEntry();
        orders.replanAll(Map.of(INGOT, 2), List.of(), RECIPES);
        assertTrue(entry.getLastPlan().success, "Default mode can plan the unselected child");
        orders.setRequirePatterns(true);
        orders.replanAll(Map.of(INGOT, 2), List.of(), RECIPES);
        assertFalse(entry.getLastPlan().success);
        assertTrue(entry.hasRoutePin(MACHINE));
    }

    @Test
    void planningAnOrderDoesNotConvertAutomaticChoicesOrFavoritesIntoPatterns(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        queue.setRequirePatterns(false);
        queue.useSuccessfulRecipeWorld(dir.resolve("server.json").toFile());
        queue.addManualTreeEntry(MACHINE, null, 1, null);
        var automatic = queue.getSelectedEntry();
        queue.addManualTreeEntry(MACHINE, null, 1, encodeIndexedChoice(ASSEMBLE));
        var temporary = queue.getSelectedEntry();
        temporary.setRoutePin(MACHINE, encodeIndexedChoice(DIRECT));
        queue.addManualTreeEntry(PLATE, null, 1, encodeIndexedChoice(PRESS));
        var generated = queue.getSelectedEntry();
        queue.replaceNeiFavorites(Map.of(PLATE.canonicalKey(), encodeIndexedChoice(PRESS)));
        queue.replanAll(Map.of(INGOT, 10), List.of(), RECIPES);
        for (var entry : List.of(automatic, temporary, generated)) assertTrue(entry.getLastPlan().success);
        assertTrue(queue.manualPins().isEmpty());
        queue.replaceNeiFavorites(Map.of());
        assertTrue(queue.patternChoices().isEmpty());
        assertEquals(encodeIndexedChoice(DIRECT), queue.getEffectivePinnedRecipes(temporary).get(MACHINE.canonicalKey()));
    }

    @Test
    void onlyExplicitSaveWritesTheSelectedBranchAndLeavesOtherOrdersAlone(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        queue.useSuccessfulRecipeWorld(dir.resolve("server.json").toFile());
        queue.addManualTreeEntry(MACHINE, null, 1, encodeIndexedChoice(ASSEMBLE));
        var order = queue.getSelectedEntry();
        order.setRoutePin(PLATE, encodeIndexedChoice(PRESS));
        var gear = ItemKey.of("test:gear");
        var form = craft("gear", gear, consumed(INGOT, 1));
        queue.addManualTreeEntry(gear, null, 1, encodeIndexedChoice(form));
        queue.replanAll(Map.of(INGOT, 3), List.of(), recipes(ASSEMBLE, PRESS, form));
        assertTrue(order.getLastPlan().success);
        assertTrue(queue.getSelectedEntry().getLastPlan().success);
        assertTrue(queue.manualPins().isEmpty());
        var plateNode = order.getLastPlan().rootTree.children.get(0);
        assertEquals(1, queue.saveTreePatterns(order, plateNode, PLATE, null));
        assertEquals(Map.of(PLATE.canonicalKey(), encodeIndexedChoice(PRESS)), queue.manualPins());
        assertFalse(order.hasRoutePin(PLATE));
        assertTrue(order.hasRoutePin(MACHINE));
        assertTrue(queue.getSelectedEntry().hasRoutePin(gear));
        var fresh = new ProductionQueue();
        fresh.useSuccessfulRecipeWorld(dir.resolve("server.json").toFile());
        assertEquals(queue.manualPins(), fresh.manualPins());
    }

    @Test
    void treeSaveOnlyIncludesHandPickedDescendantsOfTheSavedNode(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        var ore = ItemKey.of("test:ore");
        var smelt = craft("smelt", INGOT, consumed(ore, 1));
        var outside = ItemKey.of("test:other");
        queue.setRequirePatterns(false);
        queue.useSuccessfulRecipeWorld(dir.resolve("server.json").toFile());
        queue.addOrIncrement(MACHINE, null, 1);
        var entry = queue.getSelectedEntry();
        entry.setRoutePin(MACHINE, encodeIndexedChoice(ASSEMBLE));
        entry.setRoutePin(INGOT, encodeIndexedChoice(smelt));
        entry.setRoutePin(outside, encodeIndexedChoice(craft("other", outside)));
        queue.replanAll(Map.of(ore, 2), List.of(), recipes(ASSEMBLE, PRESS, smelt));
        assertTrue(entry.getLastPlan().success, entry.getLastPlan().summary);
        var root = entry.getLastPlan().rootTree;
        assertEquals(2, queue.saveTreePatterns(entry, root, MACHINE, null));
        assertEquals(Map.of(MACHINE.canonicalKey(), encodeIndexedChoice(ASSEMBLE),
                INGOT.canonicalKey(), encodeIndexedChoice(smelt)), queue.manualPins());
        assertNull(queue.patternFor(PLATE), "Automatic step between hand-picked steps must not be saved");
        assertFalse(entry.hasRoutePin(MACHINE));
        assertFalse(entry.hasRoutePin(INGOT));
        assertTrue(entry.hasRoutePin(outside));
        var fresh = new ProductionQueue();
        fresh.useSuccessfulRecipeWorld(dir.resolve("server.json").toFile());
        assertEquals(queue.manualPins(), fresh.manualPins());
    }

    @Test
    void treeSaveExcludesAutomaticAndNeiInputsAndDiscardedBranches(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        queue.useSuccessfulRecipeWorld(dir.resolve("server.json").toFile());
        queue.setRequirePatterns(false);
        queue.addNewEntryWithPinnedRecipe(MACHINE, null, 1, encodeIndexedChoice(ASSEMBLE));
        var entry = queue.getSelectedEntry();
        String press = encodeIndexedChoice(PRESS);
        queue.replaceNeiFavorites(Map.of(PLATE.canonicalKey(), press));
        queue.replanAll(Map.of(INGOT, 2), List.of(), RECIPES);
        var root = entry.getLastPlan().rootTree;
        assertEquals(1, queue.saveTreePatterns(entry, root, MACHINE, null));
        queue.replaceNeiFavorites(Map.of());
        assertNull(queue.patternFor(PLATE));
        entry.setRoutePin(PLATE, press);
        assertEquals(1, queue.saveTreePatterns(entry, root, MACHINE, encodeIndexedChoice(DIRECT)));
        assertTrue(entry.hasRoutePin(PLATE), "A different parent must not save the discarded subtree");
        assertNull(queue.patternFor(PLATE));
        assertEquals(encodeIndexedChoice(DIRECT), queue.patternFor(MACHINE));
    }

    @Test
    void unsuccessfulTreeSaveDoesNotLoseAnyHandPickedRecipes() {
        queue.addManualTreeEntry(MACHINE, null, 1, encodeIndexedChoice(ASSEMBLE));
        var entry = queue.getSelectedEntry();
        entry.setRoutePin(PLATE, encodeIndexedChoice(PRESS));
        queue.replanAll(Map.of(INGOT, 2), List.of(), RECIPES);
        var root = entry.getLastPlan().rootTree;
        assertEquals(0, queue.saveTreePatterns(entry, root, MACHINE, null), "World storage is unavailable");
        assertTrue(entry.hasRoutePin(MACHINE));
        assertTrue(entry.hasRoutePin(PLATE));
        assertTrue(queue.patterns().isEmpty());
    }

    @Test
    void generatedPatternsExpandManualOrdersAndPreserveOrderOverrides() {
        queue.addManualTreeEntry(MACHINE, null, 1, null);
        var first = queue.getSelectedEntry();
        queue.addManualTreeEntry(MACHINE, null, 1, null);
        var second = queue.getSelectedEntry();
        String assemble = encodeIndexedChoice(ASSEMBLE);
        second.setRoutePin(MACHINE, encodeIndexedChoice(DIRECT));
        queue.replaceNeiFavorites(Map.of(MACHINE.canonicalKey(), assemble));
        queue.replanAll(Map.of(INGOT, 4), List.of(), RECIPES);
        assertTrue(queue.manualPins().isEmpty());
        assertEquals(ASSEMBLE.recipeId, first.getLastPlan().rootTree.recipe.recipeId);
        assertEquals(assemble, queue.patternFor(MACHINE));
        assertEquals(DIRECT.recipeId, second.getLastPlan().rootTree.recipe.recipeId);
        queue.replaceNeiFavorites(Map.of(MACHINE.canonicalKey(), assemble, PLATE.canonicalKey(), encodeIndexedChoice(PRESS)));
        queue.replanAll(Map.of(INGOT, 4), List.of(), RECIPES);
        assertTrue(first.getLastPlan().success, first.getLastPlan().summary);
        assertTrue(first.getLastPlan().missing.isEmpty());
    }

    @Test
    void explicitChoiceOverridesThePatternForOnlyThisOrder(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        queue.useSuccessfulRecipeWorld(dir.resolve("server.json").toFile());
        assertTrue(queue.savePattern(MACHINE, encodeIndexedChoice(ASSEMBLE)));
        queue.addManualTreeEntry(MACHINE, null, 1, null);
        var order = queue.getSelectedEntry();
        order.setRoutePin(MACHINE, encodeIndexedChoice(DIRECT));
        queue.replanAll(Map.of(INGOT, 1), List.of(), RECIPES);
        assertTrue(order.getLastPlan().success);
        assertEquals(DIRECT.recipeId, order.getLastPlan().rootTree.recipe.recipeId);
        assertEquals(encodeIndexedChoice(ASSEMBLE), queue.patternFor(MACHINE));
    }

    @Test
    void bookshelfCardsKeepTheTableOrCircuitOneAssemblerAndUseTheWirelessGrid() {
        var shelf = ItemKey.of("minecraft:bookshelf");
        var wood = ItemKey.of("minecraft:planks");
        var book = ItemKey.of("minecraft:book");
        var inputs = List.of(consumed(wood, 6), consumed(book, 3));
        var grid = new ArrayList<IngredientSpec>();
        for (int i = 0; i < 9; i++) grid.add(consumed(i / 3 == 1 ? book : wood, 1));
        var shaped = new RecipeStep("craft:bookshelf", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 10, inputs, grid, true, shelf, 1, List.of());
        var assembler = new RecipeStep("gt:bookshelf", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
                1, 1, 10, inputs, List.of(), false, shelf, 1, List.of());
        var all = List.of(assembler, shaped);
        var wireless = WorldStation.aeTerminal(WorldStation.AE2_WIRELESS_POS, "WCT", true).craftingView();
        var stations = List.of(WorldStation.craftingStation(new BlockPos3(0, 64, 1), "Table"), wireless,
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), assembler.machineId, "Assembler", 1, 200, 1));
        for (var card : all) {
            var slots = (card.shaped ? grid : inputs).stream().map(spec ->
                    PinnedRecipeSpec.SlotInput.single(spec.alternatives.get(0), spec.count)).toList();
            var resolved = PinnedRecipeSpec.findBestMatchingStep(all, card.machineId, card.requiredCircuit, slots);
            assertSame(card, resolved);
            queue.addManualTreeEntry(shelf, null, 1, PinnedRecipeSpec.encodeWithFocusedInputs(resolved, slots));
            var order = queue.getSelectedEntry();
            queue.replanAll(Map.of(wood, 12, book, 6), stations, recipes(shaped, assembler));
            var plan = order.getLastPlan();
            assertTrue(plan.success, plan.summary);
            assertEquals(card.recipeId, plan.rootTree.recipe.recipeId);
            if (card == shaped) assertEquals(wireless.pos, plan.stages.get(0).station.pos);
        }
        assertTrue(queue.getPinnedRecipes().isEmpty());
    }

    @Test
    void patternsSurviveReloadAndLocalChoicesStayLocal(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        var file = dir.resolve("server.json").toFile();
        queue.useSuccessfulRecipeWorld(file);
        String assemble = encodeIndexedChoice(ASSEMBLE);
        String alternate = encodeIndexedChoice(DIRECT);
        queue.addWithPinnedRecipe(MACHINE, null, 1, alternate);
        queue.addNewEntryWithPinnedRecipe(MACHINE, null, 1, alternate);
        assertTrue(queue.getPinnedRecipes().isEmpty());
        assertFalse(queue.savePattern(MACHINE, "workbench"));
        assertTrue(queue.savePattern(MACHINE, assemble));
        assertTrue(queue.savePattern(PLATE, encodeIndexedChoice(PRESS)));

        var fresh = new ProductionQueue();
        fresh.setRequirePatterns(true);
        fresh.useSuccessfulRecipeWorld(file);
        fresh.replaceNeiFavorites(Map.of(MACHINE.canonicalKey(), alternate));
        assertEquals(assemble, fresh.getEffectivePinnedRecipes(MACHINE, 32).get(MACHINE.canonicalKey()));
        fresh.addManualTreeEntry(MACHINE, null, 2, null);
        var entry = fresh.getSelectedEntry();
        fresh.replanAll(Map.of(INGOT, 4), List.of(), RECIPES);
        assertTrue(entry.getLastPlan().success);
        assertEquals(ASSEMBLE.recipeId, entry.getLastPlan().rootTree.recipe.recipeId);
        entry.setRoutePin(MACHINE, alternate);
        assertEquals(alternate, fresh.getEffectivePinnedRecipes(entry).get(MACHINE.canonicalKey()));
        assertEquals(assemble, fresh.patternFor(MACHINE));
        entry.setRoutePin(MACHINE, null);
        assertEquals(assemble, fresh.getEffectivePinnedRecipes(entry).get(MACHINE.canonicalKey()));
        assertTrue(fresh.savePattern(MACHINE, alternate));
        assertFalse(fresh.removePattern(MACHINE.canonicalKey(), assemble));
        fresh.useSuccessfulRecipeWorld(dir.resolve("other.json").toFile());
        assertTrue(fresh.patterns().isEmpty());
        fresh.useSuccessfulRecipeWorld(file);
        assertTrue(fresh.removePattern(MACHINE.canonicalKey(), alternate));
        assertNull(fresh.patternFor(MACHINE));
        assertEquals(Map.of(PLATE.canonicalKey(), encodeIndexedChoice(PRESS)), fresh.getPinnedRecipes());
    }

    @Test
    void emptyTreeWithoutPatternsDoesNotSearchTheWholeIndex() {
        queue.addManualTreeEntry(MACHINE, null, 1, null);
        ProductionQueue.QueueEntry order = queue.getSelectedEntry();
        assertNotNull(order.getLastPlan().rootTree, "The root is selectable before earlier orders finish planning");
        assertFalse(order.getLastPlan().success);
        assertTrue(order.getLastPlan().missing.isEmpty());
        assertTrue(order.isManualTree());
        assertNull(ProductionQueue.lookupPinnedValue(queue.getEffectivePinnedRecipes(order), MACHINE));
        // 即使仓库已有成品，订单仍表示要增产 1 件。不能把它当作缺料，或自动选择配方。
        queue.replanAll(Map.of(MACHINE, 3, INGOT, 10), List.of(), key -> fail("Unexpected lookup " + key));
        ProductionPlan waiting = order.getLastPlan();
        assertFalse(waiting.success);
        assertTrue(waiting.stages.isEmpty());
        assertTrue(waiting.missing.isEmpty());
        assertNull(waiting.rootTree.recipe);
        assertEquals(MACHINE, waiting.rootTree.item);
        assertNotEquals(queue.getEffectivePinnedRecipes(order), queue.getPinnedRecipes());
    }

    @Test
    void partialStockStopsAtFirstUnselectedComponentEvenOnRetry() {
        queue.addManualTreeEntry(MACHINE, null, 1, encodeIndexedChoice(ASSEMBLE));
        ProductionQueue.QueueEntry order = queue.getSelectedEntry();
        Map<ItemKey, Integer> stock = Map.of(PLATE, 1, INGOT, 5);
        List<ProductionPlan> previews = new ArrayList<>();
        ProductionPlan blocked = ProductionPlanner.planWithPreview(MACHINE, 1, true, stock, List.of(), key -> {
            assertEquals(MACHINE, key, "An unselected ingredient must not open its recipe index");
            return RECIPES.findRecipesProducing(key);
        }, queue.getEffectivePinnedRecipes(order), null, null, previews::add, () -> false);
        assertEquals(1, previews.size());
        for (ProductionPlan plan : List.of(previews.get(0), blocked)) {
            assertFalse(plan.success);
            assertTrue(plan.stages.isEmpty());
            assertEquals(ASSEMBLE.recipeId, plan.rootTree.recipe.recipeId);
            RecipeTreeNode leaf = plan.rootTree.children.get(0);
            assertNull(leaf.recipe);
            assertEquals(PLATE, leaf.item);
            assertEquals(2, leaf.requiredCount);
            assertEquals(1, leaf.fromStockCount);
            assertEquals(1, plan.missing.get(0).missingCount);
        }
        queue.setLastDiagnosticPlan(order, blocked);
        queue.replanAll(stock, List.of(), RECIPES);
        assertFalse(order.getLastPlan().success);
        order.setRoutePin(PLATE, encodeIndexedChoice(PRESS));
        assertNull(order.getLastPlan());
        queue.replanAll(stock, List.of(), RECIPES);
        ProductionPlan ready = order.getLastPlan();
        assertTrue(ready.success, ready.summary);
        assertEquals(List.of("press", "assemble"), ready.stages.stream().map(stage -> stage.recipe.recipeId).toList());
        assertEquals(1, ready.stages.get(0).batches);
        assertNull(queue.getLastDiagnosticEntry());
        queue.replanAll(Map.of(PLATE, 2), List.of(), RECIPES);
        assertEquals(1, order.getLastPlan().stages.size(), "Stock covers the whole ingredient");
    }

    @Test
    void savedBranchAddsOneMachineButPressesOnlyMissingPlates(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        queue.useSuccessfulRecipeWorld(dir.resolve("server.json").toFile());
        queue.addManualTreeEntry(MACHINE, null, 1, encodeIndexedChoice(ASSEMBLE));
        var order = queue.getSelectedEntry();
        order.setRoutePin(PLATE, encodeIndexedChoice(PRESS));
        queue.replanAll(Map.of(INGOT, 2), List.of(), RECIPES);
        assertTrue(order.getLastPlan().success, order.getLastPlan().summary);
        assertEquals(2, queue.saveTreePatterns(order, order.getLastPlan().rootTree, MACHINE, null));
        assertFalse(order.hasRoutePin(MACHINE));
        assertFalse(order.hasRoutePin(PLATE));

        // 已有成品不抵消增产订单。锭也备足，才能发现计划是否误把现成的板再压一遍。
        for (int plates : List.of(2, 1)) {
            queue.replanAll(Map.of(MACHINE, 1, PLATE, plates, INGOT, 2), List.of(), RECIPES);
            var plan = order.getLastPlan();
            assertTrue(plan.success, plan.summary);
            assertEquals(plates == 2 ? List.of("assemble") : List.of("press", "assemble"),
                    plan.stages.stream().map(stage -> stage.recipe.recipeId).toList());
            assertEquals(1, plan.rootTree.craftedCount);
            var input = plan.rootTree.children.get(0);
            assertEquals(PLATE, input.item);
            assertEquals(plates, input.fromStockCount);
            assertEquals(2 - plates, input.craftedCount);
            assertEquals(plates == 2 ? Map.of(PLATE, 2) : Map.of(PLATE, 1, INGOT, 1), plan.baseResourcesUsed);
        }
    }

    @Test
    void exactMachineSlotCombinesOneStockedPlateWithThreePlannedPlates() {
        RecipeStep bender = new RecipeStep("bend", RecipeStep.Kind.GT_MACHINE, "gt.recipe.bender",
                1, -1, 10, List.of(consumed(PLATE, 4)), List.of(), false, MACHINE, 1, List.of());
        List<WorldStation> stations = List.of(WorldStation.gtMachine(
                new BlockPos3(0, 64, 0), bender.machineId, "Bender", 1, 102, -1));
        queue.addManualTreeEntry(MACHINE, null, 1, encodeIndexedChoice(bender));
        ProductionQueue.QueueEntry order = queue.getSelectedEntry();
        Map<ItemKey, Integer> stock = Map.of(PLATE, 1, INGOT, 3);
        queue.replanAll(stock, stations, recipes(bender, PRESS));
        assertEquals(3, order.getLastPlan().missing.get(0).missingCount);
        order.setRoutePin(PLATE, encodeIndexedChoice(PRESS));
        queue.replanAll(stock, stations, recipes(bender, PRESS));
        ProductionPlan ready = order.getLastPlan();
        assertTrue(ready.success, ready.summary);
        assertEquals(3, ready.stages.get(0).batches);
        assertEquals(1, ready.rootTree.children.get(0).fromStockCount);
        assertEquals(4, ready.stages.get(1).consumedInputs.get(PLATE));
        queue.setRequirePatterns(false);
        queue.replanAll(stock, stations, recipes(bender, PRESS));
        assertTrue(order.getLastPlan().success, "Auto-fill must keep the same pinned recipe and partial stock");
        assertEquals(3, order.getLastPlan().stages.get(0).batches);
    }

    @Test void unavailableAutomaticBranchCanUseCurrentPatternButNotReplaceManualOrStartedWork() {
        queue.addManualTreeEntry(MACHINE, null, 1, encodeIndexedChoice(ASSEMBLE));
        var entry = queue.getSelectedEntry();
        var key = PLATE.canonicalKey();
        var gaps = java.util.Set.of(PLATE);
        queue.pinRecipe(PLATE, encodeIndexedChoice(PRESS));
        var prior = Map.of(key, "old-machine", MACHINE.canonicalKey(), encodeIndexedChoice(ASSEMBLE));
        assertEquals(encodeIndexedChoice(PRESS), queue.retryMissingStations(entry, MACHINE, prior, Map.of(), gaps).get(key));
        assertEquals(prior, queue.retryMissingStations(entry, MACHINE, prior, prior, gaps));
        entry.setRoutePin(PLATE, "old-machine");
        assertEquals(prior, queue.retryMissingStations(entry, MACHINE, prior, Map.of(), gaps));
    }

    @Test
    void autoCompleteRetainsLocalChoicesAndCacheKeysSeparateModes() {
        queue.pinRecipe(MACHINE, encodeIndexedChoice(DIRECT));
        queue.addManualTreeEntry(MACHINE, null, 1, encodeIndexedChoice(ASSEMBLE));
        ProductionQueue.QueueEntry order = queue.getSelectedEntry();
        Map<ItemKey, Integer> stock = Map.of(INGOT, 2);
        Map<String, String> manual = queue.getEffectivePinnedRecipes(order);
        queue.replanAll(stock, List.of(), RECIPES);
        assertFalse(order.getLastPlan().success);
        queue.setRequirePatterns(false);
        assertNull(order.getLastPlan());
        Map<String, String> automatic = queue.getEffectivePinnedRecipes(order);
        assertNotEquals(QueuePlanCache.orderKey(List.of(), MACHINE, 1, manual, stock),
                QueuePlanCache.orderKey(List.of(), MACHINE, 1, automatic, stock));
        queue.replanAll(stock, List.of(), RECIPES);
        assertTrue(order.getLastPlan().success);
        assertEquals(ASSEMBLE.recipeId, order.getLastPlan().rootTree.recipe.recipeId);
        queue.setRequirePatterns(true);
        assertNull(order.getLastPlan());
        assertEquals(manual, queue.getEffectivePinnedRecipes(order));
        order.setRoutePin(MACHINE, null);
        assertEquals(encodeIndexedChoice(DIRECT), ProductionQueue.lookupPinnedValue(queue.getEffectivePinnedRecipes(order), MACHINE));
        assertEquals(encodeIndexedChoice(DIRECT), queue.getPinnedRecipes().get(MACHINE.canonicalKey()));
    }

    @Test
    void ordinaryOrdersNeverMergeWithManualOrIndividuallyChosenOrders() {
        assertEquals(0, queue.addManualTreeEntry(MACHINE, null, 1, null));
        assertEquals(1, queue.addManualTreeEntry(MACHINE, null, 2, encodeIndexedChoice(DIRECT)));
        queue.setRequirePatterns(false);
        assertEquals(2, queue.addOrIncrement(MACHINE, null, 3));
        assertEquals(2, queue.setOrAdd(MACHINE, null, 4));
        assertFalse(queue.getSelectedEntry().isManualTree());
        assertEquals(List.of(1, 2, 4), queue.getEntries().stream().map(ProductionQueue.QueueEntry::getCount).toList());
        assertTrue(queue.getPinnedRecipes().isEmpty());
    }

    @Test
    void selectedMachineRemainsVisibleWithoutStationAndDisabledChoiceCannotFallBack() {
        RecipeStep bender = new RecipeStep("bender", RecipeStep.Kind.GT_MACHINE, "gt.recipe.bender",
                1, -1, 10, List.of(consumed(INGOT, 1)), List.of(), false, PLATE, 1, List.of());
        queue.addManualTreeEntry(PLATE, null, 1, encodeIndexedChoice(bender));
        IRecipeSource source = recipes(bender, PRESS);
        queue.replanAll(Map.of(), List.of(), source);
        ProductionPlan missing = queue.getSelectedEntry().getLastPlan();
        assertFalse(missing.success);
        assertEquals(bender.recipeId, missing.rootTree.recipe.recipeId);
        assertTrue(missing.rootTree.isStationMissing());
        assertEquals(INGOT, missing.rootTree.children.get(0).item);
        queue.disableRecipe(bender);
        queue.replanAll(Map.of(INGOT, 1), List.of(), source);
        assertFalse(queue.getSelectedEntry().getLastPlan().success);
        assertNull(queue.getSelectedEntry().getLastPlan().rootTree.recipe);
    }

    @Test
    void waterAndReusableToolsAlsoWaitForExplicitChoices() {
        ItemKey water = ItemKey.fluid("water");
        ItemKey bucket = ItemKey.of("minecraft:bucket");
        ItemKey mold = ItemKey.of("test:mold");
        RecipeStep cast = craft("cast", PLATE, consumed(water, 1000), IngredientSpec.tool(List.of(mold), "Mold"));
        RecipeStep draw = new RecipeStep("draw", RecipeStep.Kind.WATER_FILL, "gtnhrts:water_source",
                0, -1, 10, List.of(consumed(bucket, 1)), List.of(), false, water, 1000, List.of());
        IRecipeSource source = recipes(cast, draw, craft("mold", mold, consumed(INGOT, 1)));
        List<WorldStation> stations = List.of(WorldStation.waterSource(new BlockPos3(5, 64, 2)));
        queue.addManualTreeEntry(PLATE, null, 1, encodeIndexedChoice(cast));
        ProductionQueue.QueueEntry order = queue.getSelectedEntry();
        queue.replanAll(Map.of(bucket, 1, INGOT, 1), stations, source);
        assertFalse(order.getLastPlan().success);
        assertEquals(2, order.getLastPlan().rootTree.children.size());
        assertTrue(order.getLastPlan().rootTree.children.stream().allMatch(n -> n.missing && n.recipe == null));
        order.setRoutePin(water, encodeIndexedChoice(draw));
        queue.replanAll(Map.of(bucket, 1, mold, 1), stations, source);
        assertTrue(order.getLastPlan().success, order.getLastPlan().summary);
        assertEquals("draw", order.getLastPlan().stages.get(0).recipe.recipeId);
    }

    @Test
    void usageShortcutOnlyAcceptsTheNodeOrItsImmediateParentAndKeepsOrderScope() {
        queue.addManualTreeEntry(MACHINE, null, 7, null);
        var order = queue.getSelectedEntry();
        var top = encodeIndexedChoice(ASSEMBLE);
        order.setRoutePin(MACHINE, top);
        queue.beginTreeResolution(order, INGOT, null, PLATE, false);
        assertTrue(queue.canResolve(INGOT));
        assertTrue(queue.canResolve(PLATE));
        assertFalse(queue.canResolve(MACHINE));
        queue.pinRecipeResolution(MACHINE, MACHINE, encodeIndexedChoice(DIRECT), null);
        queue.pinRecipeResolution(PLATE, PLATE, encodeIndexedChoice(PRESS), null);
        assertEquals(top, ProductionQueue.lookupPinnedValue(queue.getEffectivePinnedRecipes(order), MACHINE));
        assertTrue(order.hasRoutePin(PLATE));
        assertFalse(order.hasRoutePin(INGOT));
        assertEquals(7, order.getCount());
        assertTrue(queue.getPinnedRecipes().isEmpty());
        queue.clearPendingResolution();
        assertFalse(queue.canResolve(PLATE));
        var draft = new ProductionQueue.QueueEntry(MACHINE, null, 3, null);
        queue.beginTreeResolution(draft, PLATE, null, MACHINE, true);
        assertSame(draft, queue.pendingDraft());
        queue.pinRecipeResolution(MACHINE, MACHINE, top, null);
        assertTrue(draft.hasRoutePin(MACHINE));
        assertEquals(1, queue.size());
        queue.beginTreeResolution(order, PLATE, null, null, false);
        assertNull(queue.pendingParent());
        assertFalse(queue.canResolve(MACHINE));
    }

    @Test
    void neiResolutionTargetsOnlyTheOriginalOrderAndRejectsDeletedRows() {
        queue.addManualTreeEntry(MACHINE, null, 1, null);
        ProductionQueue.QueueEntry first = queue.getSelectedEntry();
        queue.addManualTreeEntry(MACHINE, null, 1, null);
        ProductionQueue.QueueEntry second = queue.getSelectedEntry();
        String pin = encodeIndexedChoice(PRESS);
        assertNotNull(second.getLastPlan());
        queue.beginRecipeResolution(first, PLATE, null);
        queue.pinRecipeResolution(PLATE, PLATE, pin, null);
        queue.clearPendingResolution();
        assertTrue(first.hasRoutePin(PLATE));
        assertFalse(second.hasRoutePin(PLATE));
        assertNull(second.getLastPlan(), "After the first order changes, later orders must recheck their stock");
        assertTrue(queue.getPinnedRecipes().isEmpty());
        queue.beginRecipeResolution(first, MACHINE, null);
        queue.discardEntry(first.entryId);
        queue.pinRecipeResolution(MACHINE, MACHINE, encodeIndexedChoice(ASSEMBLE), null);
        queue.clearPendingResolution();
        assertFalse(second.hasRoutePin(MACHINE));
        assertTrue(queue.getPinnedRecipes().isEmpty());
        queue.beginRecipeResolution(PLATE, null);
        queue.pinRecipeResolution(PLATE, PLATE, pin, null);
        assertEquals(pin, queue.getPinnedRecipes().get(PLATE.canonicalKey()));
    }
}
