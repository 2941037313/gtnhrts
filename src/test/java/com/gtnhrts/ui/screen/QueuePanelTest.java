package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionQueue;
import org.junit.jupiter.api.Test;

import static com.gtnhrts.ui.screen.QueuePanel.Command.*;
import static org.junit.jupiter.api.Assertions.*;

class QueuePanelTest {
    @Test void widerStartNeverFallsInsideTheRemoveButton() {
        for (int w : new int[]{188, 240, 285, 286, 363, 364, 402, 820}) {
            int remove = QueuePanel.arrowWidth(w);
            int play = w - QueuePanel.startWidth(w);
            assertTrue(play - 3 * remove > 80);
            assertTrue(w - play >= (w >= 286 ? 64 : 30));
            assertTrue(OrderBoard.cancelAt(play - 1, play, remove, 0, () -> {}));
            for (int x = play; x < w; x++)
                assertFalse(OrderBoard.cancelAt(x, play, remove, 0, () -> fail("Clicked start")));
        }
    }

    @Test void repeatedPresetsUseLatestPendingAmountAndClampBothUnits() {
        var item = ItemKey.of("test:sand");
        for (int preset : new int[]{8, 16, 32, 64}) {
            int next = OrderSheet.presetCount(item, 42, preset, false);
            assertEquals(preset, next);
            for (int i = 2; i <= 5; i++) {
                next = OrderSheet.presetCount(item, next, preset, true);
                assertEquals(i * preset, next);
            }
        }
        for (int n : new int[]{1, 10, 63}) assertEquals(64, OrderSheet.presetCount(item, n, 64, true));
        assertEquals(128, OrderSheet.presetCount(item, 65, 64, true));
        assertEquals(9999, OrderSheet.presetCount(item, 9990, 64, true));
        var water = ItemKey.fluid("water");
        assertEquals(16000, OrderSheet.presetCount(water, 8192, 8000, true));
        assertEquals(24000, OrderSheet.presetCount(water, 16000, 8000, true));
        assertEquals(1000000, OrderSheet.presetCount(water, 999999, 64000, true));
    }

    @Test void panelFitsAboveFooterAndTwoRowsKeepControlsSeparate() {
        for (int width : new int[]{300, 350, 385, 386, 430, 480, 530, 610, 850, 1280}) {
            var window = new CommanderBounds(0, 0, width, 320);
            var frame = CommanderFrame.fit(window, false);
            var button = frame.queueButton();
            var panel = QueuePanel.bounds(button, width, window.h(), 45);
            assertTrue(panel.x() >= 0 && panel.y() >= 0);
            assertTrue(panel.bottom() < button.y());
            assertEquals(button.right(), panel.right());
            for (boolean formal : new boolean[]{true, false}) for (boolean find : new boolean[]{true, false}) {
                var body = frame.body();
                var bar = RecipeWorkspace.layout(body, true, find, formal);
                var boxes = java.util.List.of(bar.back(), bar.badge(), bar.title(), bar.status(),
                        bar.action(0), bar.action(1), bar.action(2), bar.action(3), bar.start(),
                        bar.more(), bar.amount(), bar.navigation(), bar.toggle(), bar.graph());
                assertEquals(body.y() + 73, bar.graph().y());
                assertTrue(bar.start().w() >= 62);
                assertTrue(bar.badge().w() >= 64);
                assertTrue(bar.action(0).w() >= (body.w() < 346 ? 18 : 20));
                assertTrue(bar.title().w() > 40 && bar.status().w() > 40);
                if (bar.navigation().w() > 0 || find) assertTrue(bar.navigation().w() >= 220);
                if (bar.amount().w() > 0 || !find) assertTrue(bar.amount().w() >= 224);
                for (var a : boxes) {
                    if (a.w() == 0) continue;
                    assertTrue(a.x() >= body.x() && a.right() <= body.right());
                    for (var b : boxes) if (a != b && b.w() > 0)
                        assertTrue(a.right() <= b.x() || b.right() <= a.x() || a.bottom() <= b.y() || b.bottom() <= a.y());
                }
            }
        }
        assertEquals(0, QueuePanel.reveal(0, 88, 88));
        assertEquals(132, QueuePanel.reveal(4, 0, 88));
    }

    @Test void pendingRowsFollowIdentityAcrossMovesAndRemovalWhileRunningRowsStayFixed() {
        var queue = new ProductionQueue();
        for (int i = 1; i <= 4; i++) queue.addNewEntryWithPinnedRecipe(ItemKey.of("test:item"), null, i, null);
        var locked = queue.getEntries().get(1);
        var last = queue.getEntries().get(3);
        var id = last.entryId;
        queue.protectExecutingEntries(row -> row == locked);
        assertEquals(-1, QueuePanel.destination(queue, locked.entryId, REMOVE));
        assertEquals(-1, QueuePanel.destination(queue, locked.entryId, DOWN));
        assertEquals(2, QueuePanel.destination(queue, id, TOP));
        assertTrue(queue.moveEntry(3, QueuePanel.destination(queue, id, UP)));
        assertEquals(-1, QueuePanel.destination(queue, id, UP));
        assertEquals(3, QueuePanel.destination(queue, id, DOWN));
        assertEquals(2, QueuePanel.destination(queue, id, REMOVE));
        assertTrue(queue.removeByEntryId(id));
        assertEquals(-1, QueuePanel.destination(queue, id, REMOVE));
        assertSame(locked, queue.getEntries().get(1));
    }

    @Test void addingAnotherCopyKeepsRouteAndCreatesIndependentOrder() {
        var queue = new ProductionQueue();
        var item = ItemKey.of("test:item");
        var row = new ProductionQueue.QueueEntry(item, null, 8, "recipe");
        assertEquals(0, queue.enqueueDraft(row));
        var copy = row.previewWithCount(row.getCount());
        assertEquals(1, queue.enqueueDraft(copy, copy.isManualTree()));
        assertNotEquals(row.entryId, copy.entryId);
        assertEquals(queue.recipeForRepeat(row), queue.recipeForRepeat(copy));
        copy.setCount(12);
        assertEquals(8, row.getCount());
    }
}
