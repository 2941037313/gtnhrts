package com.gtnhrts.production.recipe;

import com.gtnhrts.api.ui.TreeReturnStack;
import com.gtnhrts.production.recipe.MultiblockKitSpec.CasingSlot;
import com.gtnhrts.production.recipe.MultiblockKitSpec.Part;
import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MultiblockKitTest {
    final ItemKey controller = ItemKey.of("test:controller"), casing = ItemKey.of("test:casing"),
            coil = ItemKey.of("test:coil"), hot = ItemKey.of("test:hot"), plate = ItemKey.of("test:plate"),
            steel = ItemKey.of("test:steel");
    final MultiblockKitSpec spec = new MultiblockKitSpec(controller, new CasingSlot(casing, 16, 8), List.of(
            Part.fixed("coils", List.of(coil, hot), 16),
            new Part("energy", List.of(ItemKey.of("test:energy")), 1, 1, 4, true),
            new Part("input", List.of(ItemKey.of("test:input")), 1, 0, 4, true),
            new Part("other", List.of(ItemKey.of("test:other")), 4, 4, 4, true),
            Part.fixed("muffler", List.of(ItemKey.of("test:muffler")), 1)));
    final MultiblockKitState state = new MultiblockKitState(spec);
    final ProductionQueue queue = new ProductionQueue();
    final QueueEntry row = new QueueEntry(controller, null, 1);

    @Test void shellDependsOnlyOnPhysicalOccupancy() {
        assertEquals(10, state.count(1));
        state.selectMissing(Map.of(), 1);
        assertEquals(34, state.targets().values().stream().mapToInt(n -> n).sum());
        assertTrue(state.toggle(3));
        assertEquals(10, state.effectiveCasingCount());
        assertTrue(state.adjust(3, 1));
        assertEquals(9, state.count(1));
        assertTrue(state.adjust(4, 1));
        assertEquals(8, state.count(1));
        assertFalse(state.adjust(3, 1));
        assertFalse(state.adjust(4, 1));
        assertTrue(state.adjust(4, -2));
        assertEquals(10, state.count(1));
        assertFalse(state.adjust(4, -1));
        assertFalse(state.adjust(2, -1));
        assertFalse(state.adjust(1, 1));
        assertFalse(state.adjust(6, 1));
        assertTrue(state.choose(2, hot));
        assertFalse(state.choose(2, steel));
        assertEquals(16, state.targets().get(hot));
    }

    @Test void anUncheckedInputCanChangeTierBeforeItIsAddedToTheKit() {
        var ulv = ItemKey.of("test:input_ulv");
        var mv = ItemKey.of("test:input_mv");
        var furnace = new MultiblockKitSpec(controller, new CasingSlot(casing, 16, 8),
                List.of(new Part("input", List.of(ulv, mv), 1, 0, 4, true)));
        var kit = new MultiblockKitState(furnace);
        assertFalse(kit.selected(2));
        assertTrue(kit.choose(2, mv));
        kit.apply(row);
        kit = MultiblockKitState.restore(furnace, row);
        assertEquals(mv, kit.item(2));
        assertTrue(kit.toggle(2));
        assertEquals(1, kit.targets().get(mv));
        assertFalse(kit.targets().containsKey(ulv));
    }

    @Test void tieredShellChangesTheWholeRemainingCount() {
        var upgraded = ItemKey.of("test:upgraded");
        var tiered = new MultiblockKitState(new MultiblockKitSpec(controller,
                new CasingSlot(casing, 16, 8, List.of(casing, upgraded)), spec.parts()));
        tiered.toggle(1);
        assertTrue(tiered.choose(1, upgraded));
        assertTrue(tiered.adjust(3, 1));
        assertEquals(9, tiered.targets().get(upgraded));
        assertFalse(tiered.targets().containsKey(casing));
    }

    @Test void bottomSlotsCannotBorrowSpaceFromTheTop() {
        var restricted = new MultiblockKitState(new MultiblockKitSpec(controller,
                new CasingSlot(casing, 16, 0), spec.parts(),
                List.of(new MultiblockKitSpec.Limit(Set.of("energy", "input", "other"), 8)), false));
        assertTrue(restricted.adjust(3, 2));
        assertEquals(8, restricted.count(1));
        assertFalse(restricted.adjust(4, 1));
        assertFalse(restricted.adjust(3, 1));
        assertTrue(restricted.adjust(3, -2));
        assertTrue(restricted.adjust(4, 1));
    }

    @Test void selectingMissingWithEnoughStockDoesNotCreateAnUnwantedOrder() {
        state.selectMissing(Map.of(), 1);
        var all = state.targets();
        assertFalse(state.selectMissing(all, 1));
        assertEquals(all, state.targets());
    }

    @Test void ordinaryEnqueueAndPreviewKeepOneScaledKit() {
        state.toggle(2);
        state.apply(row);
        queue.addOrIncrement(steel, null, 1);
        var preview = row.previewWithCount(2);
        assertEquals(1, queue.enqueueDraft(preview));
        assertEquals(2, queue.size());
        assertEquals(2, preview.getCount());
        assertEquals(16, preview.kitTargets().get(coil));
        assertEquals(1, row.getCount());
        assertEquals(0, queue.pendingEdge(1, true));
        assertTrue(queue.moveEntry(1, 0));
        assertTrue(queue.removeByEntryId(preview.entryId));
        assertEquals(steel, queue.getEntries().get(0).target);
    }

    @Test void partialKitDoesNotManufactureController() {
        state.selectMissing(Map.of(controller, 2, coil, 31), 2);
        assertFalse(state.selected(0));
        assertTrue(state.selected(2));
        state.apply(row);
        assertFalse(row.kitTargets().containsKey(controller));
        state.controllerOnly();
        assertFalse(state.toggle(0));
        state.apply(row);
        assertFalse(row.isKit());
    }

    @Test void savedKitRetainsUncheckedHatchesAndOrderPosition(@TempDir Path dir) {
        var file = dir.resolve("queue.json").toFile();
        queue.useQueueWorld(file);
        queue.addOrIncrement(controller, null, 2);
        state.choose(2, hot);
        state.adjust(3, 1);
        state.toggle(1);
        state.toggle(2);
        state.apply(row);
        assertEquals(0, queue.enqueueDraft(row, false, true));
        queue.addOrIncrement(controller, null, 1);
        assertEquals(2, queue.size());
        queue.flushQueue();
        var restored = new ProductionQueue();
        restored.useQueueWorld(file);
        var first = restored.getEntries().get(0);
        assertEquals(row.kitTargets(), first.kitTargets());
        assertEquals(9, first.kitTargets().get(casing));
        var kit = MultiblockKitState.restore(spec, first);
        assertEquals(2, kit.count(3));
        assertFalse(kit.selected(3));
        assertEquals(hot, kit.item(2));
        assertFalse(restored.getEntries().get(1).isKit());
        assertTrue(restored.moveEntry(0, 1));
        restored.finishEntry(first.entryId, ProductionHistory.Result.COMPLETED);
        assertEquals(1, restored.size());
        assertEquals(first.kitTargets(), restored.history().rows().get(0).draft().kitTargets());
    }

    @Test void returnBringsBackOnlyChildEdits() {
        state.toggle(2);
        state.adjust(3, 1);
        state.apply(row);
        row.setRoutePin(coil, "before");
        row.setRoutePin(casing, "untouched");
        var stack = new TreeReturnStack<MultiblockKitState>();
        stack.push(row, false, false, false, Set.of(), null, state);
        var child = row.partDraft(coil, state.count(2), null);
        var original = child.previewWithCount(16);
        assertEquals("before", queue.getEffectivePinnedRecipes(child).get(coil.canonicalKey()));
        child.selectRecipe(coil, "after");
        child.selectRecipe(steel, "steel-route");
        row.setRoutePin(casing, "updated");
        var frame = stack.pop(queue);
        frame.resolve(queue).mergePartEdits(original, child);
        assertSame(state, frame.context());
        assertEquals(9, frame.context().count(1));
        var pins = queue.getEffectivePinnedRecipes(row);
        assertEquals("after", pins.get(coil.canonicalKey()));
        assertEquals("steel-route", pins.get(steel.canonicalKey()));
        assertEquals("updated", pins.get(casing.canonicalKey()));
    }

    private RecipeStep craft(ItemKey input, int need, ItemKey output, int made) {
        return new RecipeStep(output.registryId, RecipeStep.Kind.CRAFTING_2X2, "", 0, -1, 1,
                List.of(IngredientSpec.consumed(input, need)), List.of(), false, output, made, List.of());
    }

    private ProductionPlan plan(int sets, Map<ItemKey, Integer> stock, Map<ItemKey, Integer> done) {
        row.setKitTargets(Map.of(controller, 1, coil, 1));
        var recipes = List.of(craft(steel, 1, plate, 3), craft(plate, 2, controller, 1), craft(plate, 2, coil, 1));
        return ProductionPlanner.planWithPreview(controller, sets, true, stock, List.of(),
                key -> recipes.stream().filter(step -> step.primaryOutput.equals(key)).toList(),
                queue.getEffectivePinnedRecipes(row), null, null, ignored -> {}, () -> false, done);
    }

    @Test void oneInventoryAndOneBatchForBothBranches() {
        var result = plan(1, Map.of(plate, 1, steel, 1), Map.of());
        assertTrue(result.success, result.summary);
        assertEquals(Map.of(steel, 1, plate, 1), result.baseResourcesUsed);
        assertEquals(3, result.stages.size());
        assertTrue(result.rootTree.isKitRoot());
        assertEquals(2, result.rootTree.children.size());
        assertEquals(1, result.stages.stream().filter(s -> s.recipe.primaryOutput.equals(plate)).count());
    }

    @Test void scalesAndMergesRepeatedIntermediateStages() {
        var result = plan(2, Map.of(steel, 3), Map.of());
        assertTrue(result.success, result.summary);
        assertEquals(3, result.stages.size());
        assertEquals(3, result.stages.get(0).batches);
        assertEquals(Map.of(steel, 3), result.baseResourcesUsed);
    }

    @Test void noDoubleSpendingAndNoPartialSuccess() {
        var result = plan(1, Map.of(steel, 1), Map.of());
        assertFalse(result.success);
        assertEquals(2, result.rootTree.children.size());
        assertEquals(1, result.missing.stream().mapToInt(g -> g.missingCount).sum());
    }

    @Test void aKitWithoutControllerOnlyNeedsTheCheckedPart() {
        row.setKitTargets(Map.of(coil, 2));
        var plan = ProductionPlanner.plan(controller, 2, true, Map.of(steel, 4), List.of(),
                item -> item.equals(coil) ? List.of(craft(steel, 1, coil, 1)) : List.of(),
                queue.getEffectivePinnedRecipes(row));
        assertTrue(plan.success);
        assertEquals(Map.of(coil, 4), plan.products);
        assertEquals(4, plan.stages.get(0).batches);
        assertFalse(plan.isProduct(controller));
    }

    @Test void aBatchMakingTheControllerHousingAlsoSuppliesTheOrderedShell() {
        var parts = new java.util.LinkedHashMap<ItemKey, Integer>();
        parts.put(controller, 1);
        parts.put(casing, 3);
        row.setKitTargets(parts);
        var recipes = List.of(craft(steel, 1, casing, 4), craft(casing, 1, controller, 1));
        var result = ProductionPlanner.planWithPreview(controller, 1, true, Map.of(steel, 1), List.of(),
                item -> recipes.stream().filter(step -> step.primaryOutput.equals(item)).toList(),
                queue.getEffectivePinnedRecipes(row), null, null, preview -> assertTrue(preview.missing.isEmpty()),
                () -> false);
        assertTrue(result.success);
        assertEquals(2, result.stages.size());
        assertEquals(3, result.rootTree.children.get(1).fromEarlierStages);
        assertEquals(parts, result.products);
    }

    @Test void missingPatternsAreListedByComponent() {
        queue.setRequirePatterns(true);
        var result = plan(1, Map.of(steel, 20), Map.of());
        assertFalse(result.success);
        assertTrue(result.hasMissingPattern());
        assertEquals(2, result.missing.size());
        assertTrue(result.missing.stream().allMatch(ProductionPlan.MissingRequirement::missingPattern));
    }

    @Test void confirmedControllerLeavesCoilOutstanding() {
        var result = plan(1, Map.of(controller, 1, steel, 1), Map.of(controller, 1));
        assertTrue(result.success);
        assertEquals(2, result.stages.size());
        assertEquals(coil, result.stages.get(1).recipe.primaryOutput);
        assertFalse(plan(1, Map.of(controller, 1), Map.of(controller, 1)).success);
    }
}
