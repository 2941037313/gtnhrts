package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.RecipeTreeSelection;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionHistory;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class PatternTreeDraftTest {
    private static final ItemKey FRAME = ItemKey.of("test:frame");
    private static final ItemKey PLATE = ItemKey.of("test:plate");
    private final ProductionQueue queue = new ProductionQueue();
    private final QueueEntry draft = new QueueEntry(FRAME, null, 2, "assemble");
    private final List<CompletableFuture<ProductionPlan>> checks = new ArrayList<>();
    private final PatternTreeDraft tree = new PatternTreeDraft(queue, row -> {
        var result = new CompletableFuture<ProductionPlan>();
        checks.add(result);
        return result;
    });

    private static ProductionPlan ready(ItemKey target, int count) {
        return ProductionPlan.ok(target, count, List.of(), Map.of(), Map.of(),
                RecipeTreeNode.fromStock(target, count, false));
    }

    @Test void openingAndReturningCannotSelectMergeOrReserveAnOrder() {
        queue.addOrIncrement(FRAME, null, 5);
        var previous = queue.getSelectedEntry();
        var previousPlan = ready(FRAME, 5);
        previous.setLastPlan(previousPlan);
        tree.open(draft);
        assertSame(draft, tree.entry());
        assertTrue(tree.pending());
        assertEquals(-1, tree.confirm(false));
        assertEquals(-1, tree.confirm(true));
        assertSame(previous, queue.getSelectedEntry());
        assertEquals(1, queue.size());
        tree.clear();
        tree.tick();
        assertTrue(checks.get(0).isCancelled());
        assertNull(tree.entry());
        assertNull(tree.plan());
        assertFalse(tree.pending());
        assertEquals(1, checks.size());
        assertEquals(List.of(previous), queue.getEntries());
        assertEquals(5, previous.getCount());
        assertSame(previousPlan, previous.getLastPlan());
        tree.open(previous);
        assertNull(tree.entry());
        assertEquals(1, checks.size());
    }

    @Test void aLateNetworkSnapshotRefreshesTheOpenTreeWithoutOverwritingQuantityOrStockRules() {
        var inventory = new java.util.HashMap<ItemKey, Integer>();
        var active = new PatternTreeDraft(queue, row -> {
            var result = new CompletableFuture<ProductionPlan>();
            checks.add(result);
            return result;
        }, () -> new PatternTreeDraft.Environment(0, 0, 0, false), () -> Map.copyOf(inventory));
        draft.setStockOnly(PLATE, true);
        active.open(draft);
        checks.get(0).complete(ready(FRAME, 2));
        for (int i = 0; i < 40; i++) active.tick();
        assertEquals(1, checks.size(), "An unchanged network must not repeatedly restart the planner");
        var displayed = active.plan();
        inventory.put(PLATE, 512);
        for (int i = 0; i < 40; i++) active.tick();
        assertEquals(2, checks.size(), "Wait for the new preview rather than scheduling duplicates");
        assertTrue(active.pending());
        assertSame(displayed, active.displayPlan());
        assertNull(active.plan(), "Old view is never authorized for submission");
        assertSame(draft, active.entry());
        assertEquals(2, active.entry().getCount());
        assertTrue(ProductionQueue.stockOnly(queue.getEffectivePinnedRecipes(draft), PLATE));
        checks.get(1).complete(ProductionPlan.ok(FRAME, 2, List.of(), Map.of(), Map.copyOf(inventory),
                RecipeTreeNode.fromStock(FRAME, 2, false)));
        for (int i = 0; i < 40; i++) active.tick();
        assertEquals(2, checks.size());
        assertEquals(512, active.plan().initialStockSnapshot.get(PLATE));
        inventory.clear();
        for (int i = 0; i < 20; i++) active.tick();
        assertEquals(3, checks.size(), "Removed stock cannot remain available");
        assertEquals(0, queue.size());
    }

    @Test void aMethodMenuSurvivesStationRefreshOnlyForTheSameOrderAndMaterial() {
        var inputs = new java.util.concurrent.atomic.AtomicReference<>(new PatternTreeDraft.Environment(1, 1, 1, false));
        var active = new PatternTreeDraft(queue, row -> {
            var result = new CompletableFuture<ProductionPlan>();
            checks.add(result);
            return result;
        }, inputs::get);
        var piston = ItemKey.of("test:hv_piston");
        var tree = new RecipeTreeNode(FRAME, 2, 0, 0, null, null, 2, false, true, "",
                List.of(RecipeTreeNode.missingLeaf(piston, 1, 0, false, "missing")));
        var opened = ProductionPlan.ok(FRAME, 2, List.of(), Map.of(), Map.of(), tree);
        active.open(draft);
        checks.get(0).complete(opened);
        inputs.set(new PatternTreeDraft.Environment(2, 1, 1, false));
        active.tick();
        assertTrue(active.acceptsChoice(draft, opened, piston));
        assertNull(active.plan(), "A choice is allowed during a refresh, starting is not");
        checks.get(1).complete(ProductionPlan.ok(FRAME, 2, List.of(), Map.of(), Map.of(), tree));
        assertNotSame(active.plan(), opened);
        assertTrue(active.acceptsChoice(draft, opened, piston));
        assertFalse(active.acceptsChoice(draft, opened, PLATE));
        assertFalse(active.acceptsChoice(new QueueEntry(FRAME, null, 2), opened, piston));
        active.count(3);
        assertFalse(active.acceptsChoice(draft, opened, piston));
    }

    @Test void repeatedStationScansKeepTheTreeWithoutAuthorizingTheOldResult() {
        var env = new java.util.concurrent.atomic.AtomicReference<>(new PatternTreeDraft.Environment(1, 2, 3, false));
        var active = new PatternTreeDraft(queue, row -> {
            var result = new CompletableFuture<ProductionPlan>();
            checks.add(result);
            return result;
        }, env::get);
        active.open(draft);
        var previous = ready(FRAME, 2);
        checks.get(0).complete(previous);
        env.set(new PatternTreeDraft.Environment(1, 2, 3, true));
        for (int i = 0; i < 30; i++) {
            active.tick();
            assertSame(previous, active.displayPlan());
            assertTrue(active.pending());
            assertEquals(-1, active.confirm(true));
        }
        assertEquals(1, checks.size());
        env.set(new PatternTreeDraft.Environment(1, 2, 3, false));
        active.tick();
        assertSame(previous, active.displayPlan());
        assertNull(active.plan());
        assertEquals(2, checks.size());
        var newer = ready(FRAME, 2);
        checks.get(1).complete(newer);
        assertSame(newer, active.plan());
        assertSame(newer, active.displayPlan());
    }

    @Test void changesOutsideTheBillOfMaterialsDoNotRefreshTheDraft() {
        var stock = new PreviewStock();
        var unrelated = ItemKey.of("test:log");
        var plan = ProductionPlan.ok(FRAME, 2, List.of(), Map.of(PLATE, 4), Map.of(PLATE, 10),
                RecipeTreeNode.fromStock(FRAME, 2, false));
        var items = new java.util.HashMap<>(Map.of(PLATE, 10, unrelated, 2));
        stock.capture(items);
        items.put(unrelated, 99);
        // 纯固体库存比较不依赖 Forge 启动器，单跑时也不加载 GT 的通用流体单元。
        try (var cells = org.mockito.Mockito.mockStatic(com.gtnhrts.production.recipe.ItemKeyAdapter.class)) {
            assertFalse(stock.changed(plan, items));
            items.put(PLATE, 4);
            assertFalse(stock.changed(plan, items));
            items.put(PLATE, 3);
            assertTrue(stock.changed(plan, items));
        }
    }

    @Test void successiveAmountsKeepTheDiagramButOnlyTheLastResultCanStart() {
        tree.open(draft);
        var initial = ready(FRAME, 2);
        checks.get(0).complete(initial);
        tree.count(16);
        assertSame(initial, tree.displayPlan());
        assertNull(tree.plan());
        tree.count(32);
        assertTrue(checks.get(1).isCancelled());
        assertSame(initial, tree.displayPlan());
        assertEquals(-1, tree.confirm(true));
        assertFalse(tree.acceptsChoice(draft, initial, FRAME));
        var resolved = ready(FRAME, 32);
        checks.get(2).complete(resolved);
        assertSame(resolved, tree.displayPlan());
        assertSame(resolved, tree.plan());
    }

    @Test void savingDisplayedMethodKeepsTheChoiceMenuWhileTheDraftIsRechecked() {
        tree.open(draft);
        var displayed = ready(FRAME, 2);
        checks.get(0).complete(displayed);
        tree.refresh(displayed);
        assertTrue(tree.pending());
        assertNull(tree.plan());
        assertSame(displayed, tree.displayPlan());
        assertTrue(tree.acceptsChoice(draft, displayed, FRAME));
        var updated = ready(FRAME, 2);
        checks.get(1).complete(updated);
        assertSame(updated, tree.plan());
    }

    @Test void quantityChangeRetiresTheOldPlanAndChecksTheExactNewTargetAndAmount() {
        tree.open(draft);
        checks.get(0).complete(ready(FRAME, 2));
        tree.count(2);
        assertEquals(1, checks.size());
        tree.count(7);
        assertEquals(7, draft.getCount());
        assertTrue(tree.pending());
        assertNull(tree.plan());
        assertEquals(-1, tree.confirm(true));
        checks.get(1).complete(ready(FRAME, 2));
        assertNull(tree.plan());
        tree.refresh();
        checks.get(2).complete(ready(PLATE, 7));
        assertNull(tree.plan());
        assertEquals(-1, tree.confirm(false));
        tree.refresh();
        var expected = ready(FRAME, 7);
        checks.get(3).complete(expected);
        assertSame(expected, tree.plan());
        assertTrue(queue.isEmpty());
        tree.clear();
        assertTrue(queue.isEmpty());
    }

    @Test void lateCheckCannotReplaceTheCurrentResultEvenForTheSameTargetAndQuantity() {
        var late = new CompletableFuture<ProductionPlan>() {
            @Override public boolean cancel(boolean interrupt) { return false; }
        };
        var current = new CompletableFuture<ProductionPlan>();
        var replacement = new QueueEntry(FRAME, null, 2, "alternative");
        var view = new PatternTreeDraft(queue, row -> row == draft ? late : current);
        view.open(draft);
        view.open(replacement);
        var expected = ready(FRAME, 2);
        current.complete(expected);
        assertTrue(late.complete(ready(FRAME, 2)));
        assertSame(replacement, view.entry());
        assertSame(expected, view.plan());
        assertTrue(queue.isEmpty());
    }

    @Test void patternChangesBlockStaleConfirmationAndRequestOneFreshCheck() {
        tree.open(draft);
        checks.get(0).complete(ready(FRAME, 2));
        queue.setRequirePatterns(!queue.requiresPatterns());
        assertTrue(tree.pending());
        assertNull(tree.plan());
        assertEquals(-1, tree.confirm(false));
        tree.tick();
        tree.tick();
        assertEquals(2, checks.size());
        checks.get(1).completeExceptionally(new IllegalStateException("check interrupted"));
        assertFalse(tree.pending());
        assertNull(tree.plan());
        assertEquals(-1, tree.confirm(true));
        tree.refresh();
        var fresh = ready(FRAME, 2);
        checks.get(2).complete(fresh);
        assertSame(fresh, tree.plan());
    }

    @Test void waitForStationScansAndIgnoreSupersededWorldInputs() {
        var inputs = new java.util.concurrent.atomic.AtomicReference<>(new PatternTreeDraft.Environment(5, 7, 9, true));
        var view = new PatternTreeDraft(queue, row -> {
            var result = new CompletableFuture<ProductionPlan>();
            checks.add(result);
            return result;
        }, inputs::get);
        view.open(draft);
        view.tick();
        assertTrue(view.pending());
        assertTrue(checks.isEmpty());
        inputs.set(new PatternTreeDraft.Environment(5, 7, 9, false));
        view.tick();
        checks.get(0).complete(ready(FRAME, 2));
        assertFalse(view.pending());
        inputs.set(new PatternTreeDraft.Environment(6, 7, 9, false));
        assertTrue(view.pending());
        assertEquals(-1, view.confirm(true));
        view.tick();
        inputs.set(new PatternTreeDraft.Environment(6, 8, 9, false));
        view.tick();
        assertTrue(checks.get(1).isCancelled());
        inputs.set(new PatternTreeDraft.Environment(6, 8, 10, false));
        view.tick();
        assertTrue(checks.get(2).isCancelled());
        checks.get(3).complete(ready(FRAME, 2));
        assertEquals(0, view.confirm(true));
        assertEquals(1, queue.size());
    }

    @Test void temporaryChoicesSurviveConfirmationOnlyOnTheNewOrder() {
        queue.replaceNeiFavorites(Map.of(PLATE.canonicalKey(), "hammer"));
        queue.addOrIncrement(FRAME, null, 3);
        var original = queue.getSelectedEntry();
        var saved = Map.copyOf(queue.patterns());
        long revision = queue.manualPinsRevision();
        tree.open(draft);
        draft.setRoutePin(PLATE, "bender");
        draft.setRoutePin(FRAME, "weld");
        tree.refresh();
        assertTrue(checks.get(0).isCancelled());
        checks.get(1).complete(ready(FRAME, 2));
        assertEquals("bender", queue.getEffectivePinnedRecipes(draft).get(PLATE.canonicalKey()));
        assertEquals("hammer", queue.getEffectivePinnedRecipes(original).get(PLATE.canonicalKey()));
        assertEquals("weld", queue.recipeForRepeat(draft));
        assertEquals(1, queue.size());
        assertEquals(1, tree.confirm(true));
        assertNull(tree.entry());
        assertNull(tree.plan());
        assertSame(draft, queue.getSelectedEntry());
        assertTrue(draft.isManualTree());
        assertNull(draft.getLastPlan());
        assertEquals(2, draft.getCount());
        assertEquals("bender", queue.getEffectivePinnedRecipes(queue.getSelectedEntry()).get(PLATE.canonicalKey()));
        assertEquals("weld", queue.recipeForRepeat(queue.getSelectedEntry()));
        assertEquals(3, original.getCount());
        assertFalse(original.hasRoutePin(PLATE));
        assertFalse(original.hasRoutePin(FRAME));
        assertEquals(saved, queue.patterns());
        assertEquals(revision, queue.manualPinsRevision());
        assertEquals(-1, tree.confirm(false));
        assertEquals(-1, queue.enqueueDraft(draft));
        assertEquals(2, queue.size());
    }

    @Test void missingMaterialsAllowQueueingButDoNotAllowStarting() {
        tree.open(draft);
        var shortage = ProductionPlan.fail(FRAME, 2, Map.of(),
                List.of(new ProductionPlan.MissingRequirement(PLATE, 4, "stock")),
                RecipeTreeNode.missingLeaf(FRAME, 2, 0, false, "stock"), "stock");
        checks.get(0).complete(shortage);
        assertSame(shortage, tree.plan());
        assertEquals(-1, tree.confirm(true));
        assertTrue(queue.isEmpty());
        assertEquals(0, tree.confirm(false));
        assertSame(draft, queue.getSelectedEntry());
        assertNull(draft.getLastPlan());
    }

    @Test void neiChoiceIsScopedToTheDetachedTreeEvenWhenTheQueueHasTheSameTarget() {
        queue.addOrIncrement(FRAME, null, 2);
        var previous = queue.getSelectedEntry();
        previous.setRoutePin(PLATE, "press");
        var previousPlan = ready(FRAME, 2);
        previous.setLastPlan(previousPlan);
        tree.open(draft);
        checks.get(0).complete(ready(FRAME, 2));
        queue.beginDraftResolution(draft, PLATE, null);
        tree.suspend();
        assertTrue(tree.pending());
        assertNull(tree.plan());
        assertEquals(-1, tree.confirm(true));
        assertSame(draft, queue.pendingDraft());
        assertEquals(PLATE, queue.getPendingResolutionKey());
        queue.pinRecipeResolution(FRAME, FRAME, "unrelated", null);
        assertEquals("assemble", queue.recipeForRepeat(draft));
        var actual = ItemKey.of("test:plate", 3);
        queue.pinRecipeResolution(PLATE, actual, "bender", "variant");
        var returned = queue.pendingDraft();
        queue.clearPendingResolution();
        assertNull(queue.pendingDraft());
        assertFalse(queue.isResolvingRecipe());
        assertTrue(draft.hasRoutePin(PLATE));
        assertFalse(draft.hasRoutePin(actual));
        assertEquals("bender", queue.getEffectivePinnedRecipes(draft).get(PLATE.canonicalKey()));
        assertEquals("press", queue.getEffectivePinnedRecipes(previous).get(PLATE.canonicalKey()));
        assertSame(previousPlan, previous.getLastPlan());
        assertSame(previous, queue.getSelectedEntry());
        assertTrue(queue.patterns().isEmpty());
        tree.open(returned);
        assertTrue(tree.pending());
        assertEquals(2, checks.size());
        checks.get(1).complete(ready(FRAME, 2));
        assertEquals(1, tree.confirm(false));
        assertSame(draft, queue.getSelectedEntry());
        assertEquals("bender", queue.getEffectivePinnedRecipes(draft).get(PLATE.canonicalKey()));
        assertSame(previousPlan, previous.getLastPlan());
        assertTrue(queue.patterns().isEmpty());
    }

    @Test void theLastDraftKeepsBothKindsOfPinsAndTheCountButRechecksStock() {
        var memory = new RecipeTreeSelection();
        queue.addOrIncrement(FRAME, null, 9);
        var other = queue.getSelectedEntry();
        draft.setRoutePin(PLATE, "bend");
        draft.setLastPlan(ready(FRAME, 2));
        memory.remember(draft, false);
        draft.setCount(4);
        draft.setRoutePin(PLATE, "roll");
        var restored = memory.draft(queue);
        assertNotEquals(draft.entryId, restored.entryId);
        assertEquals(2, restored.getCount());
        assertEquals("assemble", restored.getPinnedRecipeOverride());
        assertEquals("bend", queue.getEffectivePinnedRecipes(restored).get(PLATE.canonicalKey()));
        assertNull(restored.getLastPlan());
        tree.open(restored);
        assertTrue(tree.pending());
        assertNull(tree.plan());
        checks.get(0).complete(ready(FRAME, 2));
        assertEquals(2, tree.plan().targetCount);
        assertEquals(List.of(other), queue.getEntries());
        assertSame(other, queue.getSelectedEntry());
    }

    @Test void queueSelectionAndAutoAdvanceCannotHijackTheLastExplicitOrder() {
        var memory = new RecipeTreeSelection();
        queue.enqueueDraft(draft);
        memory.remember(draft, true);
        var other = new QueueEntry(FRAME, null, 10, "other-machine");
        queue.enqueueDraft(other);
        assertSame(other, queue.getSelectedEntry());
        assertSame(draft, memory.liveOrder(queue));
        assertNull(memory.draft(queue));
        draft.setCount(5);
        draft.setRoutePin(PLATE, "cut");
        queue.finishEntry(draft.entryId, ProductionHistory.Result.COMPLETED);
        assertNull(memory.liveOrder(queue));
        assertEquals(draft.entryId, memory.completed(queue).entryId());
        assertEquals(5, memory.completed(queue).count());
        var readyToInspect = memory.draft(queue);
        assertEquals(5, readyToInspect.getCount());
        assertEquals("cut", queue.getEffectivePinnedRecipes(readyToInspect).get(PLATE.canonicalKey()));
        assertNotEquals(draft.entryId, readyToInspect.entryId);
        assertNull(readyToInspect.getLastPlan());
        memory.remember(readyToInspect, false);
        assertNull(memory.completed(queue));
        queue.history().forget(queue.history().rows().get(0));
        assertEquals(5, memory.draft(queue).getCount());
        assertSame(other, queue.getSelectedEntry());
        assertEquals(List.of(other), queue.getEntries());
    }

    @Test void previousAndNextUseCurrentListOrderAndExcludePreviewsAndCancelledOrders() {
        var memory = new RecipeTreeSelection();
        var second = new QueueEntry(FRAME, null, 3, "press");
        queue.enqueueDraft(draft);
        queue.enqueueDraft(second);
        memory.remember(new QueueEntry(PLATE, null, 1), false);
        assertNull(memory.neighbour(queue, 1));
        memory.remember(second, true);
        assertSame(draft, memory.neighbour(queue, -1));
        assertNull(memory.neighbour(queue, 1));
        queue.enqueueDraft(new QueueEntry(FRAME, null, 5), true, true);
        assertSame(draft, memory.neighbour(queue, -1));
        memory.remember(draft, true);
        assertSame(second, memory.neighbour(queue, 1));
        queue.discardEntry(draft.entryId);
        assertNull(memory.neighbour(queue, 1));
        assertNull(memory.completed(queue));
    }

    @Test void openingAnotherTreeReplacesThePreviousChoiceEvenForTheSameProduct() {
        var memory = new RecipeTreeSelection();
        memory.remember(draft, false);
        var second = new QueueEntry(FRAME, null, 3, "press");
        second.setRoutePin(PLATE, "flatten");
        memory.remember(second, false);
        var latest = memory.draft(queue);
        assertEquals(3, latest.getCount());
        assertEquals("press", latest.getPinnedRecipeOverride());
        assertEquals("flatten", queue.getEffectivePinnedRecipes(latest).get(PLATE.canonicalKey()));
        queue.enqueueDraft(latest);
        memory.remember(latest, true);
        queue.clear();
        assertNotEquals(latest.entryId, memory.draft(queue).entryId);
        assertEquals(3, memory.draft(queue).getCount());
        assertTrue(queue.isEmpty());
    }

    @Test void oldWindowsCannotWriteIntoTheNextSession() {
        var first = RecipeTreeSelection.current();
        first.remember(draft, false);
        RecipeTreeSelection.newSession();
        var next = RecipeTreeSelection.current();
        assertNotSame(first, next);
        first.remember(new QueueEntry(PLATE, null, 68), false);
        assertNull(next.liveOrder(queue));
        assertNull(next.draft(queue));
    }
}
