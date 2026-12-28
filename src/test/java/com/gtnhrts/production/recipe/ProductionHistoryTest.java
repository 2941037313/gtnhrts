package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.ProductionHistory.Result;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ProductionHistoryTest {
    @TempDir Path folder;
    private final ItemKey chest = ItemKey.of("minecraft:chest", 0, "箱子");
    private final ItemKey wood = ItemKey.of("minecraft:planks");

    @Test void recentCraftsOnlyShowFinishedOrdersInNewestFirstOrder() {
        var queue = new ProductionQueue();
        queue.useQueueWorld(folder.resolve("recent.json").toFile());
        var shelf = ItemKey.of("minecraft:bookshelf", 0, "书架");
        queue.addOrIncrement(chest, null, 2);
        queue.finishEntry(queue.getSelectedEntry().entryId, Result.COMPLETED);
        queue.addOrIncrement(wood, null, 8);
        queue.finishEntry(queue.getSelectedEntry().entryId, Result.FAILED);
        queue.addOrIncrement(shelf, null, 4);
        queue.finishEntry(queue.getSelectedEntry().entryId, Result.COMPLETED);
        queue.addOrIncrement(shelf, null, 32);
        queue.finishEntry(queue.getSelectedEntry().entryId, Result.CANCELLED);

        var history = queue.history();
        var recent = history.completed();
        assertEquals(List.of(shelf, chest), recent.stream().map(ProductionHistory.Row::target).toList());
        assertEquals(4, recent.get(0).count());
        assertEquals(4, history.rows().size());
        history.forget(recent.get(0));
        assertEquals(1, history.completed().size());
        assertEquals(3, history.rows().size());
    }

    @Test void cancelledOrderReopensAsADetachedCopyWithEveryManualChoice() {
        var queue = new ProductionQueue();
        var world = folder.resolve("订单.json").toFile();
        queue.useQueueWorld(world);
        queue.addNewEntryWithPinnedRecipe(chest, null, 16, "make-box");
        var original = queue.getSelectedEntry();
        original.setRoutePin(wood, "saw");
        original.setLastPlan(ProductionPlanner.waitingForSelection(chest, 16, 16, Map.of()));
        queue.discardEntry(original.entryId);
        original.setRoutePin(wood, "other");
        original.setCount(32);
        assertTrue(queue.isEmpty());
        var opened = new ProductionQueue();
        opened.useQueueWorld(world);
        assertTrue(opened.isEmpty());
        assertEquals(1, opened.history().rows().size());
        var row = opened.history().rows().get(0);
        assertEquals(Result.CANCELLED, row.result());
        assertEquals(original.entryId, row.entryId());
        assertEquals(16, row.count());
        assertEquals("箱子", row.target().displayName);
        var copy = row.draft();
        assertNotEquals(copy.entryId, original.entryId);
        assertNull(copy.getLastPlan());
        assertEquals(16, copy.getCount());
        assertEquals("make-box", opened.recipeForRepeat(copy));
        assertEquals("saw", opened.getEffectivePinnedRecipes(copy).get(wood.canonicalKey()));
        copy.setCount(1);
        copy.setRoutePin(wood, null);
        assertTrue(opened.isEmpty());
        assertNotEquals(copy.entryId, row.draft().entryId);
        assertEquals(16, row.draft().getCount());
        assertEquals("saw", opened.getEffectivePinnedRecipes(row.draft()).get(wood.canonicalKey()));
    }

    @Test void historyShowsTheRecordedMethodAndStepCountButNeverReusesAPlan() {
        var queue = new ProductionQueue();
        var file = folder.resolve("history.json").toFile();
        queue.useQueueWorld(file);
        var recipe = new RecipeStep("box", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                List.of(IngredientSpec.consumed(wood, 8)), null, true, chest, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, null, 1, 1, Map.of(wood, 8), List.of());
        var root = new RecipeTreeNode(chest, 1, 0, 1, recipe, null, 1, false, false, "", List.of());
        queue.addOrIncrement(chest, null, 1);
        var entry = queue.getSelectedEntry();
        entry.setLastPlan(ProductionPlan.ok(chest, 1, List.of(stage), Map.of(wood, 8), Map.of(wood, 8), root));
        queue.finishEntry(entry.entryId, Result.COMPLETED);
        var reopened = new ProductionQueue();
        reopened.useQueueWorld(file);
        var row = reopened.history().rows().get(0);
        assertEquals("vanilla:crafting_table", row.machineId());
        assertEquals(1, row.plannedSteps());
        assertNull(row.draft().getLastPlan());
    }

    @Test void repeatedFailuresDoNotCreateCopiesOrDuplicateTheLiveOrder() {
        var queue = new ProductionQueue();
        var world = folder.resolve("retry.json").toFile();
        queue.useQueueWorld(world);
        queue.addNewEntryWithPinnedRecipe(chest, null, 8, "A");
        var entry = queue.getSelectedEntry();
        queue.history().record(entry, Result.FAILED);
        queue.history().record(entry, Result.FAILED);
        queue.useQueueWorld(null);
        assertTrue(queue.history().rows().isEmpty());
        queue.useQueueWorld(world);
        assertEquals(1, queue.history().rows().size());
        var retained = queue.findByEntryId(queue.history().rows().get(0).entryId());
        assertSame(queue.getSelectedEntry(), retained);
        queue.finishEntry(retained.entryId, Result.COMPLETED);
        queue.addNewEntryWithPinnedRecipe(chest, null, 9, "B");
        queue.discardEntry(queue.getSelectedEntry().entryId);
        assertEquals(List.of(Result.CANCELLED, Result.COMPLETED),
                queue.history().rows().stream().map(ProductionHistory.Row::result).toList());
        assertTrue(queue.isEmpty());
    }

    @Test void historyIsCappedWorldScopedAndRemovingOneEntryNeverTouchesTheQueue() {
        var queue = new ProductionQueue();
        var a = folder.resolve("甲.json").toFile();
        var b = folder.resolve("乙.json").toFile();
        queue.useQueueWorld(a);
        for (int i = 1; i <= ProductionHistory.LIMIT + 5; i++) {
            queue.history().record(new ProductionQueue.QueueEntry(chest, null, i), Result.COMPLETED);
        }
        queue.addNewEntryWithPinnedRecipe(wood, null, 3, "wood");
        queue.useQueueWorld(b);
        assertTrue(queue.history().rows().isEmpty());
        assertTrue(queue.isEmpty());
        queue.useQueueWorld(a);
        var previous = queue.history().rows();
        assertEquals(ProductionHistory.LIMIT, previous.size());
        assertEquals(6, previous.get(previous.size() - 1).count());
        queue.history().forget(previous.get(0));
        assertEquals(ProductionHistory.LIMIT, previous.size());
        assertEquals(ProductionHistory.LIMIT - 1, queue.history().rows().size());
        queue.useQueueWorld(null);
        queue.useQueueWorld(a);
        assertEquals(ProductionHistory.LIMIT + 4, queue.history().rows().get(0).count());
        assertEquals(wood, queue.getSelectedEntry().target);
        assertEquals(3, queue.getSelectedEntry().getCount());
    }

    @Test void legacyQueuesAndUnusableHistoryNeverLoseTheLiveOrder() throws Exception {
        var queue = new ProductionQueue();
        Path path = folder.resolve("old.json");
        String old = """
                {"version":1,"selected":0,"rows":[{"id":"4104a807-ae43-4121-9364-1122168fabec",
                "target":"minecraft:chest@0","count":3,"display":"箱子"}]}""";
        for (String json : List.of(old, old.replace("{\"version\"", "{\"history\":[{},null,7],\"version\""),
                old.replace("{\"version\"", "{\"history\":false,\"version\""))) {
            Files.writeString(path, json);
            queue.useQueueWorld(path.toFile());
            assertEquals(chest, queue.getSelectedEntry().target);
            assertTrue(queue.history().rows().isEmpty());
            queue.useQueueWorld(null);
        }
    }
}
