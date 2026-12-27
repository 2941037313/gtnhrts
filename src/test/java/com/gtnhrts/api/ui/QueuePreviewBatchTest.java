package com.gtnhrts.api.ui;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PlanStock;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import com.gtnhrts.production.recipe.QueuePlanCache;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.api.ui.QueuePreviewBatch.Result.*;
import static org.junit.jupiter.api.Assertions.*;

@Isolated
class QueuePreviewBatchTest {
    private static final ItemKey DISTILLERY = ItemKey.of("gregtech:gt.blockmachines", 531, "基础蒸馏室");
    private static final ItemKey PIPE = ItemKey.of("test:bronze_pipe");
    private final ProductionQueue queue = new ProductionQueue();

    private QueueEntry add(int count) {
        int index = queue.addNewEntryWithPinnedRecipe(DISTILLERY, null, count, null);
        return queue.getEntries().get(index);
    }

    private static ProductionPlan plan(int count) {
        return ProductionPlan.ok(DISTILLERY, count, List.of(), Map.of(), Map.of(),
                RecipeTreeNode.fromStock(DISTILLERY, count, false));
    }

    @Test
    void changingOneBranchInvalidatesPreviewExecutionAndRecipeChoiceCaches() {
        var stock = Map.of(PIPE, 4);
        QueueEntry row = add(1);
        var pins = queue.getEffectivePinnedRecipes(row);
        var context = QueuePlanCache.context(593, 2, 1, "zh_CN", null, null, List.of());
        var order = QueuePlanCache.orderKey(context, DISTILLERY, 1, pins, stock);
        try {
            var result = plan(1);
            var plans = List.of(result);
            var published = new QueuePreviewBatch(queue);
            assertEquals(CURRENT, published.finish(queue, plans, context, context, stock, stock, new PlanStock(plans, null)));
            row.setLastPlan(result);
            var pending = new QueuePreviewBatch(queue);
            var choices = CraftingUiApi.choiceCacheKey(593, 2, 1, null, PIPE, 4, DISTILLERY, 1, null,
                    stock, pins, List.of());
            QueuePlanCache.remember(order, result);
            assertTrue(published.skipAutomatic(queue, context, stock));
            assertSame(result, QueuePlanCache.get(order));

            row.setRoutePin(PIPE, "gt.recipe.extruder");
            var updatedPins = queue.getEffectivePinnedRecipes(row);
            assertNull(row.getLastPlan());
            assertFalse(published.sameOrders(queue));
            assertFalse(published.skipAutomatic(queue, context, stock));
            assertEquals(ORDER_CHANGED, pending.finish(queue, plans, true));
            assertNull(pending.snapshotFor(row));
            assertNull(QueuePlanCache.get(QueuePlanCache.orderKey(context, DISTILLERY, 1, updatedPins, stock)));
            assertNotEquals(choices, CraftingUiApi.choiceCacheKey(593, 2, 1, null, PIPE, 4, DISTILLERY, 1, null,
                    stock, updatedPins, List.of()));
        } finally {
            QueuePlanCache.forget(order);
        }
    }

    @Test
    void changingStockPublishesAReadOnlyTreeUntilAStableScanCanBeUsed() {
        QueueEntry row = add(1);
        ProductionPlan result = plan(1);
        for (int i = 0; i < 3; i++) {
            QueuePreviewBatch batch = new QueuePreviewBatch(queue);
            assertEquals(SNAPSHOT, batch.finish(queue, List.of(result), false));
            assertSame(result, batch.snapshotFor(row));
            assertNull(row.getLastPlan(), "预览成功也不能让订单就绪");
        }
        QueuePreviewBatch stable = new QueuePreviewBatch(queue);
        assertEquals(CURRENT, stable.finish(queue, List.of(result), true));
        assertNull(stable.snapshotFor(row));
    }

    @Test
    void anOldSuccessCannotRestoreAnOrderAfterAChangeInStations() {
        QueueEntry failed = new QueueEntry(DISTILLERY, null, 1);
        ProductionPlan original = ProductionPlan.fail(DISTILLERY, 1, Map.of(), List.of(),
                RecipeTreeNode.missingLeaf(DISTILLERY, 1, 0, false, "Missing"), "Missing");
        queue.setLastDiagnosticPlan(failed, original);
        QueuePreviewBatch batch = new QueuePreviewBatch(queue);
        assertEquals(SNAPSHOT, batch.finish(queue, List.of(plan(1)), false));
        assertSame(failed, queue.getLastDiagnosticEntry());
        assertSame(original, failed.getLastPlan());
        assertTrue(queue.isEmpty());
        queue.clearLastDiagnosticPlan();
        assertFalse(batch.sameOrders(queue));
    }

    @Test
    void switchingPolicyOrRemovingAnNeiHeartRejectsAnAlreadyComputedPreview() {
        QueueEntry first = add(1);
        var automatic = new QueuePreviewBatch(queue);
        queue.setRequirePatterns(true);
        assertEquals(ORDER_CHANGED, automatic.finish(queue, List.of(plan(1)), true));
        assertNull(automatic.snapshotFor(first));
        queue.replaceNeiFavorites(Map.of(DISTILLERY.canonicalKey(), "gt.recipe.assembler"));
        var withHeart = new QueuePreviewBatch(queue);
        queue.replaceNeiFavorites(Map.of());
        assertEquals(ORDER_CHANGED, withHeart.finish(queue, List.of(plan(1)), true));
        assertNull(withHeart.snapshotFor(first));
        var strict = new QueuePreviewBatch(queue);
        queue.setRequirePatterns(false);
        assertFalse(strict.sameOrders(queue));
        assertNull(first.getLastPlan());
    }

    @Test
    void changingTheFirstCountOrPinInvalidatesTheEntireReservationOrder() {
        QueueEntry first = add(1);
        QueueEntry second = add(1);
        QueuePreviewBatch beforeCount = new QueuePreviewBatch(queue);
        first.setCount(4);
        assertEquals(ORDER_CHANGED, beforeCount.finish(queue, List.of(plan(1), plan(1)), false));
        assertNull(beforeCount.snapshotFor(second));
        QueuePreviewBatch beforePin = new QueuePreviewBatch(queue);
        first.setRoutePin(PIPE, "gt.recipe.extruder");
        assertEquals(ORDER_CHANGED, beforePin.finish(queue, List.of(plan(4), plan(1)), true));
        assertNull(beforePin.snapshotFor(first));
    }

    @Test
    void sameTargetsKeepSeparateRowsAndCannotClaimADeletedRowsTree() {
        QueueEntry first = add(1);
        QueueEntry second = add(1);
        ProductionPlan a = plan(1);
        ProductionPlan b = plan(1);
        QueuePreviewBatch batch = new QueuePreviewBatch(queue);
        assertEquals(SNAPSHOT, batch.finish(queue, List.of(a, b), false));
        assertSame(a, batch.snapshotFor(first));
        assertSame(b, batch.snapshotFor(second));
        queue.remove(0);
        QueueEntry replacement = add(1);
        assertFalse(batch.sameOrders(queue));
        assertNull(batch.snapshotFor(replacement));
    }

    @Test
    void aPlanDeliveredByExecutionWinsOverAWorkerResult() {
        QueueEntry row = add(1);
        QueuePreviewBatch batch = new QueuePreviewBatch(queue);
        ProductionPlan newer = plan(1);
        row.setLastPlan(newer);
        assertEquals(SUPERSEDED, batch.finish(queue, List.of(plan(1)), false));
        assertNull(batch.snapshotFor(row));
        assertSame(newer, row.getLastPlan());
    }

    @Test
    void changingFavoritesInvalidatesTheReadOnlyResultEvenIfCountsMatch() {
        add(1);
        QueuePreviewBatch batch = new QueuePreviewBatch(queue);
        queue.replaceNeiFavorites(Map.of(PIPE.canonicalKey(), "gt.recipe.extruder"));
        assertEquals(ORDER_CHANGED, batch.finish(queue, List.of(plan(1)), false));
    }

    @Test
    void continuouslyProducedByproductDoesNotRestartPreviewOrInvalidateAFinishedBatch() {
        QueueEntry row = add(1);
        ItemKey steam = ItemKey.fluid("steam");
        List<?> context = List.of("machines", 1);
        Map<ItemKey, Integer> start = Map.of(PIPE, 40, steam, 1);
        ProductionPlan plan = ProductionPlan.ok(DISTILLERY, 1, List.of(), Map.of(PIPE, 4),
                start, RecipeTreeNode.fromStock(DISTILLERY, 1, false));
        List<ProductionPlan> plans = List.of(plan);
        QueuePreviewBatch batch = new QueuePreviewBatch(queue);
        assertEquals(CURRENT, batch.finish(queue, plans, context, context, start,
                Map.of(PIPE, 41, steam, 2), new PlanStock(plans, null)));
        row.setLastPlan(plan);
        for (int tick = 3; tick < 200; tick++) {
            assertTrue(batch.skipAutomatic(queue, context, Map.of(PIPE, 4 + tick % 5, steam, tick)));
        }
        assertFalse(batch.skipAutomatic(queue, context, Map.of(PIPE, 3)));
        assertFalse(batch.skipAutomatic(queue, List.of("machines", 2), start));
        row.setRoutePin(PIPE, "gt.recipe.extruder");
        assertFalse(batch.skipAutomatic(queue, context, start));
    }

    @Test
    void runningShortageKeepsSnapshotUntilStockSettlesOrCrossesDemand() {
        QueueEntry row = add(1);
        Map<ItemKey, Integer> start = Map.of(PIPE, 1);
        ProductionPlan missing = ProductionPlan.fail(DISTILLERY, 1, start,
                List.of(new ProductionPlan.MissingRequirement(PIPE, 7, "missing")),
                RecipeTreeNode.missingLeaf(PIPE, 8, 1, false, "missing"), "missing");
        List<ProductionPlan> plans = List.of(missing);
        QueuePreviewBatch batch = new QueuePreviewBatch(queue);
        assertEquals(SNAPSHOT, batch.finish(queue, plans, List.of(), List.of(), start, Map.of(PIPE, 2),
                new PlanStock(plans, null)));
        for (int i = 3; i < 8; i++) {
            assertTrue(batch.skipAutomatic(queue, List.of(), Map.of(PIPE, i)));
            assertSame(missing, batch.snapshotFor(row));
            assertNull(row.getLastPlan());
        }
        assertFalse(batch.skipAutomatic(queue, List.of(), Map.of(PIPE, 8)));
        assertFalse(batch.skipAutomatic(queue, List.of(), Map.of(PIPE, 7)));
        assertFalse(batch.skipAutomatic(queue, List.of(), start));
    }

    @Test
    void aNewSourceDuringPlanningDoesNotPublishAnObsoleteShortage() {
        QueueEntry row = add(1);
        QueuePreviewBatch batch = new QueuePreviewBatch(queue);
        var plans = List.of(needsFourPipes(1));
        Map<ItemKey, Integer> live = Map.of(PIPE, 1, ItemKey.of("test:other_recipe_input"), 4);
        assertEquals(SNAPSHOT, batch.finish(queue, plans, List.of(), List.of(), Map.of(PIPE, 1), live,
                new PlanStock(plans, null)));
        assertFalse(batch.skipAutomatic(queue, List.of(), live));
        assertNull(row.getLastPlan());
    }

    @Test
    void rightClickOnReadOnlyTreeReservesEarlierRowsOnly() {
        QueueEntry first = add(1);
        QueueEntry second = add(1);
        Map<ItemKey, Integer> start = Map.of(PIPE, 8);
        ProductionPlan each = ProductionPlan.ok(DISTILLERY, 1, List.of(), Map.of(PIPE, 4), start,
                RecipeTreeNode.fromStock(DISTILLERY, 1, false));
        QueuePreviewBatch batch = new QueuePreviewBatch(queue);
        List<ProductionPlan> plans = List.of(each, each);
        assertEquals(SNAPSHOT, batch.finish(queue, plans, List.of(), List.of(), start, Map.of(PIPE, 7),
                new PlanStock(plans, null)));
        assertNull(first.getLastPlan());
        Map<ItemKey, Integer> available = new LinkedHashMap<>(Map.of(PIPE, 7));
        QueuePreviewBatch.reserveEarlier(queue, second, available, batch::snapshotFor);
        assertEquals(3, available.get(PIPE));
        assertNull(second.getLastPlan());
    }

    private static ProductionPlan needsFourPipes(int available) {
        Map<ItemKey, Integer> stock = Map.of(PIPE, available);
        if (available >= 4) return ProductionPlan.ok(DISTILLERY, 1, List.of(), Map.of(PIPE, 4), stock,
                RecipeTreeNode.fromStock(PIPE, 4, false));
        return ProductionPlan.fail(DISTILLERY, 1, stock,
                List.of(new ProductionPlan.MissingRequirement(PIPE, 4 - available, "missing")),
                RecipeTreeNode.missingLeaf(PIPE, 4, available, false, "missing"), "missing");
    }

    @Test
    void firstOrderWakesUpWithoutWaitingForEnoughPipesForBoth() {
        QueueEntry first = add(1);
        QueueEntry second = add(1);
        List<ProductionPlan> plans = List.of(needsFourPipes(2), needsFourPipes(2));
        QueuePreviewBatch batch = new QueuePreviewBatch(queue);
        Map<ItemKey, Integer> stock = Map.of(PIPE, 2);
        assertEquals(CURRENT, batch.finish(queue, plans, List.of(), List.of(), stock, stock, new PlanStock(plans, null)));
        first.setLastPlan(plans.get(0));
        second.setLastPlan(plans.get(1));
        assertTrue(batch.skipAutomatic(queue, List.of(), Map.of(PIPE, 3)));
        assertFalse(batch.skipAutomatic(queue, List.of(), Map.of(PIPE, 4)), "第一单已够料，失败订单不应占用下一单库存");
    }

    @Test
    void eachOrderHasItsOwnThresholdAfterEarlierReservations() {
        PlanStock demand = new PlanStock(List.of(needsFourPipes(5), needsFourPipes(1)), null);
        Map<ItemKey, Integer> five = Map.of(PIPE, 5);
        assertTrue(demand.crossedThreshold(five, Map.of(PIPE, 3)), "第一单不再够料");
        assertFalse(demand.crossedThreshold(five, Map.of(PIPE, 7)), "第二单还差一个");
        assertTrue(demand.crossedThreshold(five, Map.of(PIPE, 8)), "第二单刚好够料");
        assertTrue(demand.same(Map.of(PIPE, 8), Map.of(PIPE, 9)));
    }

    @Test
    void newSourceCanUnblockADifferentRouteEvenWhileTheOriginalIngredientKeepsChanging() {
        QueueEntry row = add(1);
        Map<ItemKey, Integer> start = Map.of(PIPE, 1);
        List<ProductionPlan> plans = List.of(needsFourPipes(1));
        QueuePreviewBatch batch = new QueuePreviewBatch(queue);
        assertEquals(CURRENT, batch.finish(queue, plans, List.of(), List.of(), start, start, new PlanStock(plans, null)));
        row.setLastPlan(plans.get(0));
        assertTrue(batch.skipAutomatic(queue, List.of(), Map.of(PIPE, 2)));
        assertFalse(batch.skipAutomatic(queue, List.of(), Map.of(PIPE, 3, ItemKey.of("test:other_pipe"), 4)));
    }
}
