package com.gtnhrts.api.ui;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.api.ui.QueuePreviewBatch.Result.*;
import static org.junit.jupiter.api.Assertions.*;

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
}
