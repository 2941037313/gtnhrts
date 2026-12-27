package com.gtnhrts.production.recipe;

import com.gtnhrts.production.execution.TaskManager.QueueDispatchLogic;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PersistentQueueTest {
    @TempDir Path folder;

    @Test void bothOrderEntrancesAppendBehindIdleOrdersAndWakeTheHead() {
        var queue = new ProductionQueue();
        var item = ItemKey.of("test:plate");
        assertEquals(QueueDispatchLogic.EnqueueDecision.START_IMMEDIATELY,
                QueueDispatchLogic.decideOnAdd(false, queue.size()));
        assertEquals(QueueDispatchLogic.EnqueueDecision.APPEND_TO_RUNNING_QUEUE,
                QueueDispatchLogic.decideOnAdd(true, queue.size()));
        queue.addOrIncrement(item, null, 4);
        var first = queue.getSelectedEntry();
        assertEquals(QueueDispatchLogic.EnqueueDecision.APPEND_TO_RUNNING_QUEUE,
                QueueDispatchLogic.decideOnAdd(false, queue.size()));
        assertEquals(1, queue.addNewEntryWithPinnedRecipe(item, null, 7, null));
        var second = queue.getSelectedEntry();
        var tree = new ProductionQueue.QueueEntry(item, null, 2, "press");
        tree.setRoutePin(ItemKey.of("test:ingot"), "smelt");
        assertEquals(2, queue.enqueueDraft(tree));
        assertEquals(-1, queue.enqueueDraft(tree));
        assertEquals(List.of(first, second, tree), queue.getEntries());
        assertEquals(4, first.getCount());
        assertEquals(7, second.getCount());
        assertTrue(tree.hasRoutePin(ItemKey.of("test:ingot")));
        assertTrue(QueueDispatchLogic.shouldAutoLaunchIdleRunningQueue(
                true, false, false, false, false, false, queue.size()));
        assertFalse(QueueDispatchLogic.shouldAutoLaunchIdleRunningQueue(
                true, true, false, false, false, false, queue.size()));
        assertSame(first, queue.getEntries().get(QueueDispatchLogic.nextIndexAfterRemoving(-1, queue.size())));
        queue.removeByEntryId(first.entryId);
        assertSame(second, queue.getEntries().get(QueueDispatchLogic.nextIndexAfterRemoving(0, queue.size())));
    }

    @Test void quantityPreviewKeepsOnlyThisOrdersRootAndBranches() {
        var queue = new ProductionQueue();
        var box = ItemKey.of("test:box");
        var planks = ItemKey.of("test:planks");
        queue.addManualTreeEntry(box, null, 2, "craft");
        var original = queue.getSelectedEntry();
        original.setRoutePin(planks, "saw");
        var plan = ProductionPlanner.waitingForSelection(box, 2, 2, Map.of());
        original.setLastPlan(plan);
        queue.addManualTreeEntry(box, null, 12, "assemble");
        queue.getSelectedEntry().setRoutePin(planks, "compress");
        var preview = original.previewWithCount(5);
        assertNotEquals(original.entryId, preview.entryId);
        assertTrue(preview.isManualTree());
        assertEquals(5, preview.getCount());
        assertNull(preview.getLastPlan());
        assertEquals("craft", queue.recipeForRepeat(preview));
        assertEquals("saw", queue.getEffectivePinnedRecipes(preview).get(planks.canonicalKey()));
        preview.setRoutePin(box, "replacement");
        preview.setRoutePin(planks, null);
        assertEquals(2, original.getCount());
        assertEquals("craft", queue.recipeForRepeat(original));
        assertEquals("saw", queue.getEffectivePinnedRecipes(original).get(planks.canonicalKey()));
        assertSame(plan, original.getLastPlan());
        assertEquals(2, queue.size());
        assertEquals("assemble", queue.recipeForRepeat(queue.getSelectedEntry()));
    }

    @Test void editsKeepLockedRowsInPlaceAndPersistTheSelectedOrderByIdentity() {
        var queue = new ProductionQueue();
        var file = folder.resolve("orders.json").toFile();
        queue.useQueueWorld(file);
        var key = ItemKey.of("test:part");
        for (int i = 1; i <= 4; i++) queue.addNewEntryWithPinnedRecipe(key, null, i, null);
        var first = queue.getEntries().get(0);
        var locked = queue.getEntries().get(1);
        var third = queue.getEntries().get(2);
        var last = queue.getEntries().get(3);
        var plan = ProductionPlanner.waitingForSelection(key, 2, 2, Map.of());
        for (var entry : queue.getEntries()) entry.setLastPlan(plan);
        queue.protectExecutingEntries(entry -> entry == locked);
        assertFalse(queue.setCountByEntryId(locked.entryId, 7));
        queue.adjustCount(1, 2);
        assertEquals(2, locked.getCount());
        assertFalse(queue.canMoveEntry(1, 0));
        assertFalse(queue.moveEntry(2, 1));
        assertFalse(queue.moveEntry(0, 3));
        assertFalse(queue.moveEntry(3, 0));
        assertEquals(2, queue.pendingEdge(3, true));
        assertEquals(3, queue.pendingEdge(2, false));
        assertEquals(1, queue.pendingEdge(1, false));
        assertTrue(queue.setCountByEntryId(first.entryId, 9));
        assertSame(plan, locked.getLastPlan());
        assertNull(third.getLastPlan());
        assertTrue(queue.moveEntry(3, 2));
        assertSame(last, queue.getSelectedEntry());
        assertEquals(List.of(first, locked, last, third), queue.getEntries());
        queue.adjustCount(2, 1);
        assertFalse(queue.reviseOrderTotal(locked.entryId, 0));
        assertTrue(queue.reviseOrderTotal(locked.entryId, 1));
        assertTrue(queue.reviseOrderTotal(locked.entryId, 20));
        assertSame(locked, queue.getEntries().get(1));
        var restored = new ProductionQueue();
        restored.useQueueWorld(file);
        assertEquals(last.entryId, restored.getSelectedEntry().entryId);
        assertEquals(5, restored.getSelectedEntry().getCount());
        assertEquals(9, restored.getEntries().get(0).getCount());
        assertEquals(locked.entryId, restored.getEntries().get(1).entryId);
        assertEquals(20, restored.getEntries().get(1).getCount());
    }

    @Test void chosenOreEquivalentIsDisplayedWithoutRetargetingTheOrder() {
        var ic = new ItemKey("ic2:plate", 0, "IC2", Set.of("plateIron"));
        var gt = new ItemKey("gregtech:plate", 3, "GT", Set.of("plateIron"));
        var step = new RecipeStep("press", RecipeStep.Kind.GT_MACHINE, "bender", 1, -1, 20,
                List.of(IngredientSpec.consumed(ItemKey.of("test:ingot"), 1)), List.of(), false, ic, 1, List.of());
        String pin = PinnedRecipeSpec.encodePatternChoice(step, Map.of(), true, gt);
        assertNotNull(pin);
        var entry = new ProductionQueue.QueueEntry(ic, null, 1, pin);
        assertEquals(gt, entry.displayTarget());
        assertEquals(ic, entry.target);
        assertEquals(gt, entry.previewWithCount(6).displayTarget());
        entry.setRoutePin(ic, null);
        assertEquals(ic, entry.displayTarget());
        entry.setRoutePin(ic, pin);
        assertEquals(gt, entry.displayTarget());
        assertEquals(ic, entry.target);
    }

    @Test void retainsEntryIdentityAndRouteWithoutMergingOrReplayingPlans() {
        var queue = new ProductionQueue();
        var world = folder.resolve("one.json").toFile();
        queue.useQueueWorld(world);
        var part = new ItemKey("test:part", 2, "部件", Set.of("component"));
        queue.addNewEntryWithPinnedRecipe(part, null, 4, "machine");
        queue.addManualTreeEntry(part, null, 7, "route");
        var manual = queue.getSelectedEntry();
        manual.setRoutePin(ItemKey.fluid("water"), "well");
        queue.flushQueue();
        var restored = new ProductionQueue();
        restored.useQueueWorld(world);
        assertEquals(2, restored.size());
        var row = restored.getSelectedEntry();
        assertEquals(manual.entryId, row.entryId);
        assertEquals(7, row.getCount());
        assertTrue(row.isManualTree());
        assertTrue(row.hasRoutePin(ItemKey.fluid("water")));
        assertTrue(row.target.hasOreTag("component"));
        assertEquals("machine", restored.getEntries().get(0).getPinnedRecipeOverride());
        assertEquals("machine", restored.recipeForRepeat(restored.getEntries().get(0)));
        assertEquals("route", restored.recipeForRepeat(row));
        row.setRoutePin(part, "replacement");
        assertEquals("replacement", restored.recipeForRepeat(row));
        row.setRoutePin(part, null);
        assertNull(restored.recipeForRepeat(row));
        assertNull(row.getLastPlan());
        restored.removeByEntryId(row.entryId);
        var next = new ProductionQueue();
        next.useQueueWorld(world);
        assertEquals(1, next.size());
        next.clear();
        next.useQueueWorld(null);
        next.useQueueWorld(world);
        assertTrue(next.isEmpty());
    }

    @Test void disconnectAndWorldSwitchKeepMeltAndOtherOrdersSeparate() {
        var q = new ProductionQueue();
        var a = folder.resolve("one.json").toFile();
        var b = folder.resolve("two.json").toFile();
        var key = ItemKey.fromCanonicalKey("ticfluid:iron.molten@0");
        q.useQueueWorld(a);
        q.addOrIncrement(key, null, 14400);
        q.useQueueWorld(b);
        assertTrue(q.isEmpty());
        q.addOrIncrement(ItemKey.of("test:other"), null, 2);
        q.useQueueWorld(null);
        assertTrue(q.isEmpty());
        q.useQueueWorld(a);
        assertEquals(1, q.size());
        assertTrue(q.getSelectedEntry().target.isSmelteryFluid());
        assertEquals(14400, q.getSelectedEntry().getCount());
    }
}
