package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionQueue;
import org.junit.jupiter.api.Test;

import static com.gtnhrts.ui.screen.QueuePanel.Command.*;
import static org.junit.jupiter.api.Assertions.*;

class QueuePanelTest {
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
        assertEquals(9999, OrderSheet.presetCount(item, 9990, 64, true));
        var water = ItemKey.fluid("water");
        assertEquals(24000, OrderSheet.presetCount(water, 16000, 8000, true));
        assertEquals(1000000, OrderSheet.presetCount(water, 999999, 64000, true));
    }

    @Test void panelFitsAboveFooterAndToolbarAlwaysReservesFiveActions() {
        for (int width : new int[]{300, 480, 850, 1280}) {
            var window = new CommanderBounds(0, 0, width, 320);
            var frame = CommanderFrame.fit(window, false);
            var button = frame.queueButton();
            var panel = QueuePanel.bounds(button, width, window.h(), 45);
            assertTrue(panel.x() >= 0 && panel.y() >= 0);
            assertTrue(panel.bottom() < button.y());
            assertEquals(button.right(), panel.right());
            var bar = RecipeWorkspace.toolbar(frame.body().top(33));
            assertTrue(bar.x() > frame.body().x() + 34);
            assertEquals(frame.body().right(), bar.right());
            for (int i = 0; i < 5; i++) assertTrue(bar.cell(i, 5, 3).w() >= 22);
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
