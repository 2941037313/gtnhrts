package com.gtnhrts.rts.step1.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.autocore.storage.flow.FlowRequest;
import com.gtnhrts.rts.automation.step1.order.OrderQueueView;
import static com.gtnhrts.rts.step1.order.OrderFakes.COBBLE;
import static com.gtnhrts.rts.step1.order.OrderFakes.FURNACE;
import static com.gtnhrts.rts.step1.order.OrderFakes.PLANKS;
import static com.gtnhrts.rts.step1.order.OrderFakes.STONE;
import com.gtnhrts.rts.step1.order.OrderTestSupport.Harness;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** S04 happy-path coverage: one real 8-cobblestone -> furnace order, queue serialization, batches. */
final class CraftOrderFlowTest {

    private static final int MAX_TICKS = 400;

    private static void awaitState(Harness h, String taskId, TaskState wanted, int maxTicks) {
        int used = h.runUntil(() -> h.stateOf(taskId).equals(wanted.name()), maxTicks);
        assertTrue(used >= 0, "order " + taskId + " did not reach " + wanted + " (state="
                + h.stateOf(taskId) + ", failure=" + failureOf(h, taskId) + ", view=" + h.view() + ")");
    }

    private static String failureOf(Harness h, String taskId) {
        TaskView view = h.task(taskId);
        return view == null || view.failure() == null ? "" : view.failure().code() + "/"
                + view.failure().messageKey() + view.failure().args();
    }

    @Test
    void singleOrderFetchesWalksOpensPlacesCraftsAndConservesItems() {
        Harness h = new Harness();
        h.seedChestCobble(8);
        String taskId = h.order("plan-s04", 1);
        awaitState(h, taskId, TaskState.COMPLETED, MAX_TICKS);

        TaskView view = h.task(taskId);
        assertEquals(TaskState.COMPLETED, view.state());
        assertEquals(1, view.progress().done());
        assertEquals(1, view.progress().total());

        // Conservation: chest -8, player +1 furnace, grid/cursor/window clean.
        assertEquals(0, h.chestCount(COBBLE), "chest must lose the 8 cobblestone");
        assertEquals(0, h.playerCount(COBBLE), "all fetched cobblestone is consumed");
        assertEquals(1, h.playerCount(FURNACE), "exactly one furnace enters the player inventory");
        assertEquals(0, h.workbench.gridStackCount(), "crafting grid empty after craft");
        assertEquals(0, h.workbench.cursorCount(), "cursor empty");
        assertEquals("CLOSED", h.workbench.state().name(), "window closed after craft");
        assertEquals(0, h.workbench.gridCount(COBBLE));

        // Fetch went through the real FlowArgs grammar with the configured chest as the only source.
        assertEquals(1, h.totalFetches());
        FlowRequest fetch = h.fetch.requests.get(0);
        assertEquals(1, fetch.sources().size());
        assertEquals(OrderFakes.CHEST_ID, fetch.sources().get(0).value());
        assertEquals(1, fetch.items().size());
        ResourceAmount item = fetch.items().get(0);
        assertEquals(COBBLE, item.key());
        assertEquals(8L, item.amount());

        // Navigated to the chest first, then to the workbench.
        assertEquals(2, h.nav.starts, "walk to chest + walk to workbench");
        assertEquals(10, h.totalClicks(), "1 pickup + 8 right-click places + 1 shift-click craft");
        assertEquals(1, h.totalOpens());

        // No active order, queue unblocked, evidence readable.
        assertTrue(h.view().activeTaskId().isEmpty());
        assertFalse(h.view().blocked());
        Map<String, String> evidence = h.orders.evidence(taskId);
        assertEquals("COMPLETED", evidence.get("outcome"));
        assertEquals("1", evidence.get("batches.done"));
        assertEquals("1", evidence.get("outputs.produced"));
        assertTrue(h.orders.evidence(taskId).get("recipe").startsWith("vanilla:crafting/shaped/3x3/"));

        // No further clicks once completed.
        int clicksAtDone = h.totalClicks();
        h.run(10);
        assertEquals(clicksAtDone, h.totalClicks());
        assertEquals("COMPLETED", h.stateOf(taskId));
    }

    @Test
    void secondOrderWaitsWhileFirstIsActiveAndRunsAfterwards() {
        Harness h = new Harness();
        h.seedChestCobble(16);
        String first = h.order("plan-a", 1);
        String second = h.order("plan-b", 1);

        assertTrue(h.runUntil(() -> h.stateOf(first).equals("RUNNING"), 10) >= 0);
        // While the first order is active the second stays DRAFT (queued), never READY/RUNNING.
        for (int i = 0; i < 12; i++) {
            h.tick();
            assertEquals("DRAFT", h.stateOf(second), "second order must wait in the queue");
            TaskState firstState = h.task(first).state();
            assertTrue(firstState == TaskState.RUNNING || firstState == TaskState.COMPLETED
                    || firstState == TaskState.READY || firstState == TaskState.WAITING);
        }
        assertEquals("DRAFT", h.stateOf(second));
        OrderQueueView view = h.view();
        assertTrue(view.activeTaskId().equals(first));
        assertTrue(h.entry(second).queuedDraft(), "waiting order is shown as queued draft");

        awaitState(h, first, TaskState.COMPLETED, MAX_TICKS);
        assertEquals("DRAFT", h.stateOf(second), "second order is not started by completion itself");
        h.tick();
        awaitState(h, second, TaskState.COMPLETED, MAX_TICKS);

        assertEquals(0, h.chestCount(COBBLE));
        assertEquals(2, h.playerCount(FURNACE));
        assertEquals(2, h.totalFetches());
        // The second order sees the stock view still reporting the first order's fetched cobble
        // (W3 stock is not updated by crafting), opens the workbench, discovers the live inventory
        // is short through the snapshot, closes, fetches, and re-opens: one extra probe open.
        assertEquals(3, h.totalOpens());
        assertEquals(20, h.totalClicks());
        assertEquals(4, h.nav.starts, "two orders x (walk to chest + walk to workbench)");
    }

    @Test
    void shapelessRecipeWithoutStoredLayoutPlacesRowMajorAndYieldsOutputCount() {
        Harness h = new Harness();
        RecipeId recipeId = h.addShapelessPlanksRecipe();
        h.useShapelessPlanksRule();
        h.seedChest(COBBLE, 1);
        h.seedChest(STONE, 1);
        String taskId = h.order("plan-shapeless", recipeId, 1);
        awaitState(h, taskId, TaskState.COMPLETED, MAX_TICKS);

        assertEquals(4, h.playerCount(PLANKS), "planks recipe yields 4 per craft");
        assertEquals(0, h.playerCount(COBBLE));
        assertEquals(0, h.playerCount(STONE));
        assertEquals(0, h.chestCount(COBBLE));
        assertEquals(0, h.chestCount(STONE));
        assertEquals(0, h.workbench.gridStackCount());
        assertEquals(1, h.totalFetches());
        FlowRequest fetch = h.fetch.requests.get(0);
        assertEquals(2, fetch.items().size(), "two distinct materials fetched in one instruction");
        assertEquals(1, fetch.sources().size(), "both materials come from the same chest");
    }

    @Test
    void quantityTwoFetchesAllMaterialsAndCraftsTwoBatches() {
        Harness h = new Harness();
        h.seedChestCobble(16);
        String taskId = h.order("plan-qty2", 2);
        awaitState(h, taskId, TaskState.COMPLETED, MAX_TICKS + 200);

        TaskView view = h.task(taskId);
        assertEquals(2, view.progress().done());
        assertEquals(2, view.progress().total());
        assertEquals(0, h.chestCount(COBBLE));
        assertEquals(2, h.playerCount(FURNACE));
        assertEquals(0, h.playerCount(COBBLE));
        assertEquals(0, h.workbench.gridStackCount());
        assertEquals(0, h.workbench.cursorCount());
        assertEquals("CLOSED", h.workbench.state().name());
        assertEquals(1, h.totalFetches(), "single upfront fetch covers both batches");
        assertEquals(16L, h.fetch.requests.get(0).items().get(0).amount());
        assertEquals(1, h.totalOpens(), "workbench opened once and reused for the second batch");
        assertEquals(21, h.totalClicks(), "batch1: pickup+8 places+remainder return+craft; batch2: pickup+8 places+craft");
        assertEquals("2", h.orders.evidence(taskId).get("batches.done"));
        assertEquals("2", h.orders.evidence(taskId).get("outputs.produced"));
    }

    @Test
    void materialsAlreadyInPlayerInventoryAreNotFetched() {
        Harness h = new Harness();
        h.seedPlayerCobble(8);
        String taskId = h.order("plan-inventory", 1);
        awaitState(h, taskId, TaskState.COMPLETED, MAX_TICKS);

        assertEquals(0, h.totalFetches(), "no fetch when the player already holds the materials");
        assertEquals(0, h.chestCount(COBBLE));
        assertEquals(1, h.playerCount(FURNACE));
        assertEquals(0, h.playerCount(COBBLE));
        assertEquals(0, h.workbench.gridStackCount());
        assertEquals("CLOSED", h.workbench.state().name());
    }

    @Test
    void queueViewReportsProgressAndNoActiveOrderAfterCompletion() {
        Harness h = new Harness();
        h.seedChestCobble(8);
        String taskId = h.order("plan-view", 1);
        OrderQueueView.Entry queued = h.entry(taskId);
        assertEquals("DRAFT", queued.state());
        assertEquals(1, queued.quantity());
        assertEquals(0, queued.done());
        assertEquals("plan-view", queued.planId());
        assertEquals("vanilla:crafting/shaped/3x3/furnace0000000001", queued.recipeId());
        assertEquals(FURNACE.canonical(), queued.goalKey());
        assertTrue(queued.canPause() || queued.state().equals("DRAFT"));
        assertTrue(queued.canCancel());
        assertFalse(queued.recovering());

        awaitState(h, taskId, TaskState.COMPLETED, MAX_TICKS);
        OrderQueueView.Entry done = h.entry(taskId);
        assertEquals("COMPLETED", done.state());
        assertEquals(1, done.done());
        assertFalse(done.canCancel());
        assertFalse(done.canResume());
        assertFalse(h.view().blocked());
        assertTrue(h.view().activeTaskId().isEmpty());
    }
}
