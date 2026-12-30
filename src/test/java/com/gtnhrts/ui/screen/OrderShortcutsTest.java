package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class OrderShortcutsTest {
    @TempDir Path dir;
    private final ProductionQueue queue = new ProductionQueue();
    private final ItemKey board = ItemKey.of("test:board");
    private final ItemKey wire = ItemKey.of("test:wire");
    private final ItemKey machine = ItemKey.of("test:machine");

    private RecipeTreeNode node(ItemKey item, int need, int have, RecipeTreeNode... children) {
        var step = new RecipeStep("make", RecipeStep.Kind.GT_MACHINE, "test:press", 1, -1, 10,
                List.of(), List.of(), false, item, 8, List.of());
        return new RecipeTreeNode(item, need, have, 8, step, null, 1, false, false, "", List.of(children));
    }

    @Test void rootOrLastChoiceSavesOnceAndRefreshesImmediately() {
        queue.useSuccessfulRecipeWorld(dir.resolve("world.json").toFile());
        var root = node(board, 2, 0);
        var other = PinnedRecipeSpec.encodeIndexedChoice(new RecipeStep("other", RecipeStep.Kind.GT_MACHINE,
                "test:etch", 1, -1, 10, List.of(), List.of(), false, board, 1, List.of()));
        assertFalse(OrderShortcuts.pattern(queue, board, null, null, null).canSave());
        var first = OrderShortcuts.pattern(queue, board, root, null, other);
        assertTrue(first.canSave());
        assertNotEquals(other, first.pin());
        var refreshes = new AtomicInteger();
        assertTrue(first.save(queue, refreshes::incrementAndGet));
        assertFalse(first.save(queue, refreshes::incrementAndGet));
        var after = OrderShortcuts.pattern(queue, board, root, first.pin(), null);
        assertTrue(after.saved());
        assertFalse(after.canSave());
        var last = OrderShortcuts.pattern(queue, board, null, null, other);
        assertTrue(last.save(queue, refreshes::incrementAndGet));
        assertFalse(OrderShortcuts.pattern(queue, board, null, null, other).canSave());
        assertTrue(OrderShortcuts.pattern(queue, board, root, first.pin(), null).saved());
        assertEquals(2, refreshes.get());
    }

    @Test void duplicateCheckIncludesTheStockOnlyInputsOfTheDisplayedMethod() {
        queue.useSuccessfulRecipeWorld(dir.resolve("world.json").toFile());
        var root = node(board, 2, 0);
        var plain = OrderShortcuts.pattern(queue, board, root, null, null);
        assertTrue(plain.save(queue, () -> {}));
        String locked = PinnedRecipeSpec.withStockOnlyInputs(plain.pin(), java.util.Set.of(wire.canonicalKey()));
        var variant = OrderShortcuts.pattern(queue, board, root, locked, null);
        assertTrue(variant.canSave());
        assertTrue(variant.save(queue, () -> {}));
        assertTrue(OrderShortcuts.pattern(queue, board, root, locked, null).saved());
        assertTrue(queue.hasPattern(board, plain.pin()));
    }

    @Test void failedWriteDoesNotRefreshOrPretendToBeSaved() {
        var action = OrderShortcuts.pattern(queue, board, node(board, 1, 0), null, null);
        assertFalse(action.save(queue, () -> fail("no world")));
        assertTrue(action.canSave());
    }

    @Test void demandUsesNetInputsNotRoundedProductionAndAccumulatesAllBranches() {
        var root = node(machine, 1, 0, node(board, 5, 2), node(wire, 2, 0,
                RecipeTreeNode.missingLeaf(board, 7, 3, false, "short")), RecipeTreeNode.fromStock(board, 9, false));
        assertEquals(7, ProductionQueue.childDemand(root, board));
        assertEquals(2, ProductionQueue.childDemand(root, wire));
        assertEquals(0, ProductionQueue.childDemand(root, machine));
        assertEquals(0, ProductionQueue.childDemand(node(machine, 1, 0, RecipeTreeNode.fromStock(board, 5, false)), board));
        assertNull(queue.enqueueChild(null, root, machine));
    }

    @Test void limitsAndUnitsAreAppliedBeforeConvertingToInt() {
        var fluid = ItemKey.fluid("molten.test");
        for (var item : List.of(board, fluid)) {
            var root = node(machine, 1, 0, node(item, Integer.MAX_VALUE, 0), node(item, 42, 0));
            assertEquals(ProductionQueue.QueueEntry.maxAllowedCount(item), queue.enqueueChild(null, root, item).getCount());
        }
        assertEquals(288, ProductionQueue.childDemand(node(machine, 1, 0, node(fluid, 432, 144)), fluid));
    }

    @Test void subtreeDraftAndMakeFirstShareTheDisplayedRouteWithoutWritingPatterns() {
        var parent = new ProductionQueue.QueueEntry(machine, null, 3);
        var foil = ItemKey.of("test:foil");
        var cleared = ItemKey.of("test:cleared");
        var stored = ItemKey.of("test:stored");
        var auto = node(foil, 1, 0);
        var branch = node(board, 6, 1, node(wire, 5, 0), auto, node(cleared, 1, 0), node(stored, 1, 0));
        var root = node(machine, 3, 0, branch, node(board, 4, 2));
        parent.selectRecipe(wire, "draw");
        parent.setRoutePin(cleared, null);
        parent.setStockOnly(stored, true);
        queue.enqueueDraft(parent);
        var before = queue.getEffectivePinnedRecipes(parent);
        var draft = ProductionQueue.childDraft(parent, root, branch);
        assertEquals(7, draft.getCount());
        assertEquals(List.of(parent), queue.getEntries());
        assertSame(parent, queue.getSelectedEntry());
        assertEquals(3, parent.getCount());
        assertEquals(before, queue.getEffectivePinnedRecipes(parent));
        var pins = queue.getEffectivePinnedRecipes(draft);
        assertTrue(PinnedRecipeSpec.matchesExactRecipe(branch.recipe, pins.get(board.canonicalKey())));
        assertTrue(PinnedRecipeSpec.matchesExactRecipe(auto.recipe, pins.get(foil.canonicalKey())));
        assertEquals("draw", pins.get(wire.canonicalKey()));
        assertTrue(ProductionQueue.useStock(pins, wire));
        assertTrue(draft.clearedRouteKeys().contains(cleared.canonicalKey()));
        assertFalse(draft.hasRoutePin(cleared));
        assertTrue(ProductionQueue.stockOnly(pins, stored));
        assertEquals(pins, queue.getEffectivePinnedRecipes(queue.enqueueChild(parent, root, board)));
        assertTrue(queue.manualPins().isEmpty());
    }

    @Test void selectedOccurrenceWinsWhenOneItemHasTwoAutomaticMethods() {
        var first = node(board, 1, 0);
        var method = new RecipeStep("alternate", RecipeStep.Kind.GT_MACHINE, "test:etch", 1, -1, 10,
                List.of(), List.of(), false, board, 1, List.of());
        var second = new RecipeTreeNode(board, 2, 0, 2, method, null, 2, false, false, "", List.of());
        var root = node(machine, 1, 0, first, second);
        var draft = ProductionQueue.childDraft(null, root, second);
        var queued = queue.enqueueChild(null, root, board, second);
        for (var entry : List.of(draft, queued)) {
            assertEquals(3, entry.getCount());
            assertTrue(PinnedRecipeSpec.matchesExactRecipe(method, queue.getEffectivePinnedRecipes(entry).get(board.canonicalKey())));
        }
    }

    @Test void fullyStockedChildrenStillOpenAClampedDraft() {
        for (int count : new int[]{1, 42, Integer.MAX_VALUE}) {
            var child = RecipeTreeNode.fromStock(board, count, false);
            var root = node(machine, 1, 0, child);
            assertEquals(Math.min(count, 9999), ProductionQueue.childDraft(null, root, child).getCount());
            assertNull(ProductionQueue.childDraft(null, root, root));
            assertNull(queue.enqueueChild(null, root, board));
        }
        assertTrue(queue.getEntries().isEmpty());
    }

    @Test void childKeepsOnlyItsOwnBranchPinsAndPrecedesParent() {
        var other = ItemKey.of("test:other");
        var root = node(machine, 1, 0, node(board, 5, 2, node(wire, 2, 0)), node(other, 1, 0));
        var parent = new ProductionQueue.QueueEntry(machine, null, 1);
        parent.selectRecipe(board, "etch");
        parent.selectRecipe(wire, "draw");
        parent.setUseStock(wire, false);
        parent.selectRecipe(other, "press");
        queue.enqueueDraft(parent);
        var child = queue.enqueueChild(parent, root, board);
        assertEquals(List.of(child, parent), queue.getEntries());
        assertEquals(3, child.getCount());
        var pins = queue.getEffectivePinnedRecipes(child);
        assertEquals("etch", pins.get(board.canonicalKey()));
        assertEquals("draw", pins.get(wire.canonicalKey()));
        assertFalse(ProductionQueue.useStock(pins, wire));
        assertFalse(child.hasRoutePin(other));
        assertTrue(parent.hasRoutePin(other));
        assertSame(child, queue.getSelectedEntry());
    }

    @Test void runningPrefixIsPreservedAndDraftGoesLastWithoutStarting() {
        var parent = new ProductionQueue.QueueEntry(machine, null, 1);
        var locked = new ProductionQueue.QueueEntry(wire, null, 3);
        var tail = new ProductionQueue.QueueEntry(board, null, 22);
        for (var order : List.of(parent, locked, tail)) queue.enqueueDraft(order);
        queue.protectExecutingEntries(order -> order == parent || order == locked);
        var tree = node(machine, 1, 0, node(board, 6, 1));
        var events = new ArrayList<String>();
        OrderShortcuts.makeFirst(queue, parent, tree, board, events::add, () -> events.add("refresh"));
        var first = queue.getSelectedEntry();
        assertEquals(List.of(parent, locked, first, tail), queue.getEntries());
        assertEquals(List.of("queue", "refresh"), events);
        var draft = new ProductionQueue.QueueEntry(machine, null, 1);
        var second = queue.enqueueChild(draft, tree, board);
        assertEquals(List.of(parent, locked, first, tail, second), queue.getEntries());
        assertSame(second, queue.getSelectedEntry());
        assertEquals(5, second.getCount());
    }
}
