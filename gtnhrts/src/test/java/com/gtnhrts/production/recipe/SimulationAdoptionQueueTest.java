package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 仿真成功后回填配方树：QueueEntry 上的内存态仿真计划生命周期。
 * 回填后配方树直接展示 lastPlan；点「生产」时 TaskManager.launchQueueEntry 消费它作为 prepared plan；
 * 任何改动订单（数量 / pin / 手选）都会清掉回填，回到普通规划。
 */
class SimulationAdoptionQueueTest {

    private static ProductionPlan plan(ItemKey target, int count) {
        return ProductionPlan.ok(target, count, List.of(), Map.of(), Map.of(),
                RecipeTreeNode.fromStock(target, count, false));
    }

    @Test
    void adoptedPlanBecomesTreePlanAndIsFlaggedForPreparedStart() {
        ItemKey target = ItemKey.of("test:adopt_ingot");
        QueueEntry entry = new QueueEntry(target, null, 32);
        ProductionPlan simPlan = plan(target, 32);
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(target, 0);
        List<?> context = List.of("ctx");

        assertFalse(entry.hasSimulationPlan());
        entry.adoptSimulationPlan(simPlan, stock, context);

        assertTrue(entry.hasSimulationPlan(), "adopted simulation plan must be visible as prepared plan");
        assertSame(simPlan, entry.getLastPlan(), "recipe tree must display the simulated plan");
        assertSame(simPlan, entry.getSimulationPlan());
        assertSame(stock, entry.getSimulationStock());
        assertSame(context, entry.getSimulationContext());
    }

    @Test
    void clearingAdoptionKeepsDisplayedPlanButDisablesPreparedStart() {
        ItemKey target = ItemKey.of("test:adopt_clear");
        QueueEntry entry = new QueueEntry(target, null, 4);
        ProductionPlan simPlan = plan(target, 4);

        entry.adoptSimulationPlan(simPlan, Map.of(target, 1), List.of());
        entry.clearSimulationPlan();

        assertFalse(entry.hasSimulationPlan());
        assertNull(entry.getSimulationPlan());
        assertNull(entry.getSimulationStock());
        assertNull(entry.getSimulationContext());
        assertSame(simPlan, entry.getLastPlan(), "clearSimulationPlan must not erase the tree by itself");
    }

    @Test
    void editingCountInvalidatesAdoptedSimulationPlan() {
        ItemKey target = ItemKey.of("test:adopt_count");
        QueueEntry entry = new QueueEntry(target, null, 8);
        entry.adoptSimulationPlan(plan(target, 8), Map.of(target, 1), List.of());

        entry.setCount(16);

        assertFalse(entry.hasSimulationPlan(), "count change must invalidate the adopted simulation plan");
        assertNull(entry.getLastPlan(), "count change also invalidates the displayed plan");
        assertEquals(16, entry.getCount());
    }

    @Test
    void editingPinsOrManualFlagInvalidatesAdoptedSimulationPlan() {
        ItemKey target = ItemKey.of("test:adopt_pin");
        QueueEntry entry = new QueueEntry(target, null, 2);
        entry.adoptSimulationPlan(plan(target, 2), Map.of(target, 1), List.of());
        entry.setPinnedRecipeOverride("some-recipe");
        assertFalse(entry.hasSimulationPlan(), "recipe override change must invalidate adoption");

        entry.adoptSimulationPlan(plan(target, 2), Map.of(target, 1), List.of());
        entry.setRoutePin(ItemKey.of("test:adopt_sub"), "some-sub-recipe");
        assertFalse(entry.hasSimulationPlan(), "route pin change must invalidate adoption");

        entry.adoptSimulationPlan(plan(target, 2), Map.of(target, 1), List.of());
        entry.setManualTree(true);
        assertFalse(entry.hasSimulationPlan(), "switching to manual tree must invalidate adoption");
    }
}
