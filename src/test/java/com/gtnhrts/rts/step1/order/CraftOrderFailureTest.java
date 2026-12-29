package com.gtnhrts.rts.step1.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.automation.step1.contract.Step1OrderIntake;
import com.gtnhrts.rts.automation.step1.order.OrderCodes;
import com.gtnhrts.rts.automation.step1.order.OrderQueueRuntime;
import com.gtnhrts.rts.automation.step1.order.OrderQueueView;
import static com.gtnhrts.rts.step1.order.OrderFakes.COBBLE;
import static com.gtnhrts.rts.step1.order.OrderFakes.FURNACE;
import static com.gtnhrts.rts.step1.order.OrderFakes.STONE;
import com.gtnhrts.rts.step1.order.OrderTestSupport.Harness;
import org.junit.jupiter.api.Test;

/** Failure/negative coverage: stop, preserve, never replay and never fake success. */
final class CraftOrderFailureTest {

    private static final int MAX_TICKS = 400;

    private static void awaitTerminal(Harness h, String taskId, int maxTicks) {
        int used = h.runUntil(() -> {
            TaskState state = h.task(taskId).state();
            return state == TaskState.COMPLETED || state == TaskState.FAILED
                    || state == TaskState.CANCELLED || state == TaskState.NEEDS_ATTENTION;
        }, maxTicks);
        assertTrue(used >= 0, "order " + taskId + " stayed non-terminal: " + h.view());
    }

    private static String failureCode(Harness h, String taskId) {
        TaskView view = h.task(taskId);
        assertNotNull(view, "task exists");
        assertNotNull(view.failure(), "terminal failure present: " + h.view());
        return view.failure().code();
    }

    private static void assertNoSideEffects(Harness h) {
        assertEquals(0, h.totalOpens(), "no workbench opened");
        assertEquals(0, h.totalClicks(), "no click sent");
        assertEquals(0, h.playerCount(FURNACE), "no item produced");
    }

    @Test
    void insufficientConfirmedStockFailsAtInitWithoutAnyWorldAction() {
        Harness h = new Harness();
        h.seedChestCobble(3);
        String taskId = h.order("plan-short", 1);
        awaitTerminal(h, taskId, 40);
        assertEquals("FAILED", h.stateOf(taskId));
        assertEquals(OrderCodes.CODE_INSUFFICIENT_MATERIALS, failureCode(h, taskId));
        assertNoSideEffects(h);
        assertEquals(0, h.totalFetches(), "no fetch instruction for an already-short stock");
        assertEquals(0, h.nav.starts, "no walking for an impossible order");
        assertEquals(3, h.chestCount(COBBLE), "chest untouched");
        assertEquals(0, h.playerCount(COBBLE), "player untouched");
    }

    @Test
    void unknownStockIsNotTreatedAsZeroAndFailsExplicitly() {
        Harness h = new Harness();
        h.seedChestCobble(8);
        h.stock.known = false;
        h.stock.unknownReasonKey = "rts.automation.step1.test.unknown";
        String taskId = h.order("plan-unknown", 1);
        awaitTerminal(h, taskId, 40);
        assertEquals("FAILED", h.stateOf(taskId));
        assertEquals(OrderCodes.CODE_STOCK_UNKNOWN, failureCode(h, taskId));
        assertNoSideEffects(h);
        assertEquals(0, h.totalFetches());
    }

    @Test
    void missingCraftingTableFailsWithStationUnavailable() {
        Harness h = new Harness();
        h.seedChestCobble(8);
        h.stations.removeTable();
        String taskId = h.order("plan-no-table", 1);
        awaitTerminal(h, taskId, 40);
        assertEquals("FAILED", h.stateOf(taskId));
        assertEquals(OrderCodes.CODE_STATION_UNAVAILABLE, failureCode(h, taskId));
        assertNoSideEffects(h);
        assertEquals(0, h.totalFetches());
    }

    @Test
    void unreachableCraftingTableFailsWithStationUnreachable() {
        Harness h = new Harness();
        h.seedChestCobble(8);
        h.stations.tableSpots = java.util.List.of();
        String taskId = h.order("plan-blocked", 1);
        awaitTerminal(h, taskId, 40);
        assertEquals("FAILED", h.stateOf(taskId));
        assertEquals(OrderCodes.CODE_STATION_UNREACHABLE, failureCode(h, taskId));
        assertNoSideEffects(h);
        assertEquals(0, h.totalFetches());
    }

    @Test
    void navigationPlanFailureStopsBeforeFetch() {
        Harness h = new Harness();
        h.seedChestCobble(8);
        h.nav.failPlan = true;
        String taskId = h.order("plan-no-path", 1);
        awaitTerminal(h, taskId, 60);
        assertEquals("FAILED", h.stateOf(taskId));
        assertEquals(OrderCodes.CODE_NAV_FAILED, failureCode(h, taskId));
        assertNoSideEffects(h);
        assertEquals(0, h.totalFetches(), "fetch is never issued when the player cannot reach the chest");
    }

    @Test
    void workbenchOpenOrConfirmFailureFailsWithWindowCodeAndNoClicks() {
        Harness openFail = new Harness();
        openFail.seedChestCobble(8);
        openFail.workbench.failOpen = true;
        String a = openFail.order("plan-open-fail", 1);
        awaitTerminal(openFail, a, 120);
        assertEquals("FAILED", openFail.stateOf(a));
        assertEquals(OrderCodes.CODE_WINDOW_OPEN_FAILED, failureCode(openFail, a));
        assertEquals(1, openFail.totalOpens());
        assertEquals(0, openFail.totalClicks(), "open failure sends no click");
        assertEquals(0, openFail.playerCount(FURNACE));

        Harness confirmFail = new Harness();
        confirmFail.seedChestCobble(8);
        confirmFail.workbench.failConfirm = true;
        String b = confirmFail.order("plan-confirm-fail", 1);
        awaitTerminal(confirmFail, b, 120);
        assertEquals("FAILED", confirmFail.stateOf(b));
        assertEquals(OrderCodes.CODE_WINDOW_OPEN_FAILED, failureCode(confirmFail, b));
        assertEquals(1, confirmFail.totalOpens());
        assertEquals(0, confirmFail.totalClicks());
    }

    @Test
    void nonEmptyGridAtOpenIsPreservedWithoutClicksAndParksQueueUntilWindowGone() {
        Harness h = new Harness();
        h.seedChestCobble(8);
        h.workbench.putGridStack(0, STONE, 2);
        String taskId = h.order("plan-foreign-grid", 1);
        awaitTerminal(h, taskId, 120);
        assertEquals("FAILED", h.stateOf(taskId));
        assertEquals(OrderCodes.CODE_SCENE_NOT_EMPTY, failureCode(h, taskId));
        assertEquals(1, h.totalOpens());
        assertEquals(0, h.totalClicks(), "a non-empty scene is never clicked or unwound");
        assertEquals(2, h.workbench.gridCount(STONE), "foreign grid contents preserved");
        assertEquals("CONFIRMED", h.workbench.state().name(), "window left open for the user");
        assertTrue(h.entry(taskId).parked());
        OrderQueueView view = h.view();
        assertTrue(view.blocked());
        assertEquals(OrderQueueRuntime.BLOCK_PARKED, view.blockReason());
        assertEquals(taskId, view.blockTaskId());

        // A parked scene blocks promotion; nothing is clicked while it stays open.
        h.run(10);
        assertEquals(0, h.totalClicks());
        assertTrue(h.view().blocked());
        // Queue already contains one FAILED order; a new DRAFT order must wait while parked.
        String next = h.order("plan-after-cleanup", 1);
        h.run(10);
        assertEquals("DRAFT", h.stateOf(next), "new order waits while the unsafe scene is parked");

        // User closes the workbench: the parked scene is observed gone and the queue unblocks.
        h.workbench.forceLost();
        h.tick();
        assertFalse(h.entry(taskId).parked(), "park released once the window is gone");
        assertNotEquals(OrderQueueRuntime.BLOCK_PARKED, h.view().blockReason(),
                "parked scene no longer blocks; the queued order may now be promoted");
        // Simulate the user having cleared the foreign items; the queued order now runs.
        h.workbench.putGridStack(0, STONE, 0);
        int used = h.runUntil(() -> h.stateOf(next).equals("COMPLETED"), MAX_TICKS);
        assertTrue(used >= 0, "queued order completes after cleanup: " + h.view());
        assertEquals(1, h.playerCount(FURNACE));
        assertEquals("FAILED", h.stateOf(taskId), "failed order stays FAILED for review");
    }

    @Test
    void rejectedClickStopsImmediatelyWithoutReplayAndPreservesScene() {
        Harness h = new Harness();
        h.seedChestCobble(8);
        h.workbench.script(com.gtnhrts.rts.api.interact.ClickStatus.ACCEPTED,
                com.gtnhrts.rts.api.interact.ClickStatus.ACCEPTED,
                com.gtnhrts.rts.api.interact.ClickStatus.REJECTED);
        String taskId = h.order("plan-click-rejected", 1);
        awaitTerminal(h, taskId, 120);
        assertEquals("FAILED", h.stateOf(taskId));
        assertEquals(OrderCodes.CODE_CLICK_NOT_ACCEPTED, failureCode(h, taskId));
        assertEquals(3, h.totalClicks(), "pickup + 2 places, then stop: no retry/replay");
        assertEquals(1, h.workbench.gridCount(COBBLE), "accepted placements preserved");
        assertEquals(7, h.workbench.cursorCount(), "cursor stack preserved");
        assertEquals(COBBLE.canonical(), h.workbench.cursorToken(), "cursor holds the remaining cobblestone");
        assertEquals("CONFIRMED", h.workbench.state().name(), "window left open");
        assertTrue(h.entry(taskId).parked());
        int clicks = h.totalClicks();
        h.run(15);
        assertEquals(clicks, h.totalClicks(), "no click after a non-accepted outcome");
        assertEquals(0, h.playerCount(FURNACE), "never claims success");
        assertEquals(8, h.playerCount(COBBLE) + h.chestCount(COBBLE) + h.workbench.gridCount(COBBLE)
                + h.workbench.cursorCount(), "no item lost or duplicated");
    }

    @Test
    void timeoutAndUnknownClicksStopWithoutReplay() {
        for (com.gtnhrts.rts.api.interact.ClickStatus forced : new com.gtnhrts.rts.api.interact.ClickStatus[] {
                com.gtnhrts.rts.api.interact.ClickStatus.TIMEOUT,
                com.gtnhrts.rts.api.interact.ClickStatus.UNKNOWN,
                com.gtnhrts.rts.api.interact.ClickStatus.PARTIAL}) {
            Harness h = new Harness();
            h.seedChestCobble(8);
            h.workbench.script(com.gtnhrts.rts.api.interact.ClickStatus.ACCEPTED, forced);
            String taskId = h.order("plan-click-" + forced.name().toLowerCase(), 1);
            awaitTerminal(h, taskId, 120);
            assertEquals("FAILED", h.stateOf(taskId), forced + ": task fails");
            assertEquals(OrderCodes.CODE_CLICK_NOT_ACCEPTED, failureCode(h, taskId), forced + ": stable code");
            assertEquals(2, h.totalClicks(), forced + ": pickup + one uncertain place, then stop");
            assertEquals(8, h.workbench.cursorCount(), forced + ": picked-up stack preserved");
            assertEquals(0, h.workbench.gridCount(COBBLE), forced + ": no unconfirmed placement applied");
            assertEquals("CONFIRMED", h.workbench.state().name(), forced + ": window kept for review");
            assertTrue(h.entry(taskId).parked());
            int clicks = h.totalClicks();
            h.run(12);
            assertEquals(clicks, h.totalClicks(), forced + ": never replayed");
            assertEquals(0, h.playerCount(FURNACE), forced + ": no fake success");
            assertEquals(8, h.chestCount(COBBLE) + h.playerCount(COBBLE) + h.workbench.gridCount(COBBLE)
                    + h.workbench.cursorCount(), forced + ": conserved");
        }
    }

    @Test
    void acceptedClickWithMismatchingReadbackFailsParkedWithoutReplay() {
        Harness h = new Harness();
        h.seedChestCobble(8);
        h.workbench.swallowNextAccepted = true; // first PICKUP reports ACCEPTED but changes nothing
        String taskId = h.order("plan-readback-mismatch", 1);
        awaitTerminal(h, taskId, 120);
        assertEquals("FAILED", h.stateOf(taskId));
        assertEquals(OrderCodes.CODE_READBACK_MISMATCH, failureCode(h, taskId));
        assertEquals(1, h.totalClicks(), "mismatch detected before any further click");
        assertEquals(8, h.playerCount(COBBLE), "scene preserved");
        assertEquals(0, h.workbench.cursorCount());
        assertEquals("CONFIRMED", h.workbench.state().name());
        assertTrue(h.entry(taskId).parked());
        int clicks = h.totalClicks();
        h.run(12);
        assertEquals(clicks, h.totalClicks(), "no replay after readback mismatch");
        assertEquals(0, h.playerCount(FURNACE));
    }

    @Test
    void fullInventoryAtCraftPrepUnwindsMaterialsAndFailsExplicitly() {
        Harness h = new Harness();
        RecipeId big = h.addBigOutputRecipe();
        h.useBigFurnaceRule();
        // 8 cobble in slot 10 + 35 full stone stacks: after placing, only the freed slot is free (64)
        // while the recipe yields 100 furnaces -> capacity check must fail before clicking output.
        h.workbench.putPlayerStack(10, COBBLE, 8);
        h.fillInventoryWithStone(11, 45);
        h.syncStockPlayer();
        String taskId = h.order("plan-full", big, 1);
        awaitTerminal(h, taskId, 200);
        assertEquals("FAILED", h.stateOf(taskId));
        assertEquals(OrderCodes.CODE_INVENTORY_FULL, failureCode(h, taskId));
        assertEquals("100", h.task(taskId).failure().args().get("need"));
        assertEquals("64", h.task(taskId).failure().args().get("free"));

        // Cleanup: grid unwound, window closed, no item lost or produced.
        assertEquals(0, h.workbench.gridStackCount(), "grid unwound");
        assertEquals(0, h.workbench.cursorCount(), "cursor empty");
        assertEquals("CLOSED", h.workbench.state().name(), "window closed safely");
        assertEquals(8, h.playerCount(COBBLE), "all materials back in the inventory");
        assertEquals(35 * 64, h.playerCount(STONE), "other inventory stacks untouched");
        assertEquals(0, h.playerCount(FURNACE), "no furnace produced");
        assertEquals(0, h.chestCount(COBBLE));
        assertFalse(h.entry(taskId).parked(), "clean failure is not parked");
        assertFalse(h.view().blocked());
        // No click ever targeted the result slot (slot 0).
        for (ClickOp click : h.workbench.clicks()) {
            assertTrue(click.slot() != 0, "result slot never clicked when the output cannot fit");
        }
        assertEquals(17, h.totalClicks(), "1 pickup + 8 places + 8 unwind shift-clicks");
    }

    @Test
    void fetchFailureAfterAdmissionFailsExplicitlyWithoutOpeningWorkbench() {
        Harness h = new Harness();
        h.seedChestCobble(8);
        h.fetch.forcedOutcome = InstructionStatus.FAILED;
        h.fetch.forcedCode = "RTS-RES-002";
        String taskId = h.order("plan-fetch-fail", 1);
        awaitTerminal(h, taskId, 120);
        assertEquals("FAILED", h.stateOf(taskId));
        assertEquals(OrderCodes.CODE_INSUFFICIENT_MATERIALS, failureCode(h, taskId));
        assertEquals(1, h.totalFetches());
        assertEquals(0, h.totalOpens(), "bench not opened when fetch failed");
        assertEquals(0, h.totalClicks());
        assertEquals(8, h.chestCount(COBBLE), "failed fetch leaves the chest unchanged");
        assertEquals(0, h.playerCount(FURNACE));
        h.run(10);
        assertEquals(1, h.totalFetches(), "failed fetch is never replayed");
    }

    @Test
    void fetchUncertainMarksNeedsAttentionAndNeverReplays() {
        Harness h = new Harness();
        h.seedChestCobble(8);
        h.fetch.forcedOutcome = InstructionStatus.UNCERTAIN;
        String taskId = h.order("plan-fetch-uncertain", 1);
        awaitTerminal(h, taskId, 120);
        assertEquals("NEEDS_ATTENTION", h.stateOf(taskId));
        assertEquals("RTS-CORE-009", failureCode(h, taskId), "scheduler marks UNCERTAIN as attention");
        assertEquals(1, h.totalFetches());
        assertEquals(0, h.totalOpens());
        assertEquals(0, h.totalClicks());
        assertEquals(0, h.playerCount(FURNACE));
        OrderQueueView.Entry entry = h.entry(taskId);
        assertTrue(entry.canAcknowledge());
        assertFalse(entry.canResume());
        int fetches = h.totalFetches();
        h.run(15);
        assertEquals(fetches, h.totalFetches(), "uncertain fetch never replayed");
        assertEquals("NEEDS_ATTENTION", h.stateOf(taskId));
    }

    @Test
    void unreachableOrMissingChestSourceFailsWithSourceUnavailable() {
        Harness h = new Harness();
        h.seedChestCobble(8);
        h.stations.chestTargetResolvable = false;
        String taskId = h.order("plan-chest-gone", 1);
        awaitTerminal(h, taskId, 60);
        assertEquals("FAILED", h.stateOf(taskId));
        assertEquals(OrderCodes.CODE_SOURCE_UNAVAILABLE, failureCode(h, taskId));
        assertNoSideEffects(h);
        assertEquals(0, h.totalFetches());

        Harness noCatalog = new Harness();
        noCatalog.seedChestCobble(8);
        noCatalog.stations.entries.clear(); // only the player entry/chest entry known to the catalog
        String second = noCatalog.order("plan-no-catalog", 1);
        awaitTerminal(noCatalog, second, 60);
        assertEquals("FAILED", noCatalog.stateOf(second));
        assertEquals(OrderCodes.CODE_SOURCE_UNAVAILABLE, failureCode(noCatalog, second));
        assertNoSideEffects(noCatalog);
        assertEquals(0, noCatalog.totalFetches());
    }

    @Test
    void intakeRejectsQuantityAboveSupportedMaximum() {
        Harness h = new Harness();
        Step1OrderIntake.Result result = h.intake("plan-qty17", 17);
        assertFalse(result.accepted());
        assertEquals(OrderCodes.CODE_QUANTITY, result.code());
        assertEquals(0, h.rootChildren(), "no task created for an unsupported quantity");
        assertTrue(h.entries().isEmpty());
        // Boundary: 16 is accepted as DRAFT and can be queued.
        Step1OrderIntake.Result max = h.intake("plan-qty16", 16);
        assertTrue(max.accepted());
        assertEquals("DRAFT", h.stateOf(max.taskId()));
    }
}
