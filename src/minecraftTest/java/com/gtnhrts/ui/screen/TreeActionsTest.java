package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.production.execution.TaskManager;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TreeActionsTest {
    @Test void completedPageDoesNotReplanOrSwitchToTheNextOrder() throws Exception {
        var queue = new ProductionQueue();
        var item = ItemKey.of("test:casing");
        var shell = new ProductionQueue.QueueEntry(item, null, 2);
        var board = new ProductionQueue.QueueEntry(ItemKey.of("test:board"), null, 1);
        queue.enqueueDraft(board);
        queue.enqueueDraft(shell);
        var screen = mock(LiquidCommanderScreen.class);
        var tree = new PatternTreeDraft(queue, order -> { throw new AssertionError("Unexpected preview"); });
        var field = LiquidCommanderScreen.class.getDeclaredField("patternTree");
        field.setAccessible(true);
        field.set(screen, tree);
        com.gtnhrts.api.ui.RecipeTreeSelection.newSession();
        try (var queues = mockStatic(ProductionQueue.class, CALLS_REAL_METHODS)) {
            queues.when(ProductionQueue::get).thenReturn(queue);
            var workspace = new RecipeWorkspace(screen);
            workspace.selectOrder(shell);
            queue.finishEntry(shell.entryId, com.gtnhrts.production.recipe.ProductionHistory.Result.COMPLETED);
            var record = queue.history().rows().get(0);
            assertSame(record, workspace.page(false, Set.of()));
            assertTrue(workspace.taskPage());
            assertFalse(workspace.switchOrder(-1));
            workspace.selectOrder(board);
            workspace.selectCompleted(record);
            assertSame(record, workspace.page(false, Set.of()));
            assertNull(tree.entry());
            assertEquals(List.of(board), queue.getEntries());
        } finally {
            com.gtnhrts.api.ui.RecipeTreeSelection.newSession();
        }
    }

    @Test void onlyAcceptedOrdersCloseTheConsole() {
        var screen = mock(LiquidCommanderScreen.class);
        doCallRealMethod().when(screen).finishTreeStart(any());
        var failed = UiActionResult.fail("missing", "Need one hammer");
        screen.finishTreeStart(failed);
        verify(screen).showResult(failed);
        verify(screen, never()).requestAnimatedClose();
        screen.finishTreeStart(UiActionResult.ok("Started"));
        verify(screen).requestAnimatedClose();
    }

    @Test void busyActionsStayBrightForAQuarterSecondButCannotExecute() {
        var screen = mock(LiquidCommanderScreen.class);
        var workspace = new RecipeWorkspace(screen);
        var row = new ProductionQueue.QueueEntry(ItemKey.of("test:order"), null, 2);
        Runnable start = mock(Runnable.class);
        for (boolean stale : new boolean[]{true, false}) {
            for (long elapsed : new long[]{0, 90, 180, 249, 250, 400}) {
                boolean loading = RecipeWorkspace.showLoading(1, 1 + elapsed * 1_000_000L);
                var view = new RecipeWorkspace.View(row, null, !stale, stale, false, false,
                        false, false, true, 2, false, false, false, -1, -1, 0, 0, loading, 0, 0);
                var click = workspace.guarded(view, start);
                assertEquals(elapsed >= 250, click == null);
                if (click != null) click.run();
            }
        }
        verify(screen, times(8)).showToast(anyString());
        verifyNoInteractions(start);
    }

    @Test void clickingDuringDebounceCommitsTheQuantityButOnlyTheNewPreviewCanStart() throws Exception {
        var screen = mock(LiquidCommanderScreen.class);
        var item = ItemKey.of("test:order");
        var row = new ProductionQueue.QueueEntry(item, null, 2);
        var plan = ProductionPlan.ok(item, 2, List.of(), Map.of(), Map.of(), RecipeTreeNode.fromStock(item, 2, false));
        var next = new CompletableFuture<ProductionPlan>();
        var tree = new PatternTreeDraft(new ProductionQueue(), order -> order.getCount() == 2
                ? CompletableFuture.completedFuture(plan) : next);
        // Replace only the game-backed preview on the mock screen. Use real draft and workspace transitions.
        var field = LiquidCommanderScreen.class.getDeclaredField("patternTree");
        field.setAccessible(true);
        field.set(screen, tree);
        tree.open(row);
        try (var tasks = mockStatic(TaskManager.class)) {
            tasks.when(TaskManager::get).thenReturn(mock(TaskManager.class));
            var workspace = new RecipeWorkspace(screen);
            var first = workspace.view(false, true, Set.of());
            Runnable start = mock(Runnable.class);
            var oldClick = workspace.guarded(first, start);
            workspace.scheduleAmount(first, 8);
            oldClick.run();
            assertEquals(8, row.getCount());
            var waiting = workspace.view(false, true, Set.of());
            assertSame(plan, waiting.plan());
            assertTrue(waiting.stalePlan());
            workspace.guarded(waiting, start).run();
            verifyNoInteractions(start);
            next.complete(ProductionPlan.ok(item, 8, List.of(), Map.of(), Map.of(), RecipeTreeNode.fromStock(item, 8, false)));
            var updated = workspace.view(false, true, Set.of());
            assertEquals(8, updated.plan().targetCount);
            oldClick.run();
            verifyNoInteractions(start);
            workspace.guarded(updated, start).run();
            verify(start).run();
        }
    }

    @Test void onlyTheLastCellCancelsAndRightClickRemainsAvailable() {
        Runnable cancel = mock(Runnable.class);
        for (int width : new int[]{180, 300}) {
            int size = width >= 240 ? 26 : 21;
            for (int x = 0; x <= width; x++) {
                assertEquals(x >= width - size && x < width, OrderBoard.cancelAt(x, width, size, 0, cancel));
                assertFalse(OrderBoard.cancelAt(x, width, size, 1, cancel));
            }
        }
        verify(cancel, times(47)).run();
    }
}
