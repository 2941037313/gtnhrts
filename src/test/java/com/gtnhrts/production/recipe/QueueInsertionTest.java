package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class QueueInsertionTest {
    private final ProductionQueue queue = new ProductionQueue();
    private final QueueEntry first = new QueueEntry(ItemKey.of("test:a"), null, 1);
    private final QueueEntry second = new QueueEntry(ItemKey.of("test:b"), null, 2);
    private final QueueEntry added = second.previewWithCount(3);

    @Test void idleInsertionAndOrdinaryAppendPersistSelection(@TempDir Path dir) {
        var file = dir.resolve("queue.json").toFile();
        queue.useQueueWorld(file);
        queue.enqueueDraft(first);
        assertEquals(0, queue.enqueueDraft(added, true, true));
        assertEquals(1, queue.getEntries().indexOf(first));
        assertSame(added, queue.getSelectedEntry());
        queue.flushQueue();
        var restored = new ProductionQueue();
        restored.useQueueWorld(file);
        assertEquals(added.entryId, restored.getSelectedEntry().entryId);
        assertEquals(0, restored.getSelectedIndex());
        assertEquals(2, queue.enqueueDraft(second, false));
        assertEquals(List.of(added, first, second), queue.getEntries());
    }

    @Test void insertsAfterProtectedHeadAndInvalidatesLaterReservations() {
        queue.enqueueDraft(first);
        queue.enqueueDraft(second);
        var plan = ProductionPlanner.waitingForSelection(first.target, 1, 1, Map.of());
        first.setLastPlan(plan);
        second.setLastPlan(plan);
        queue.protectExecutingEntries(row -> row == first);
        assertEquals(1, queue.enqueueDraft(added, false, true));
        assertEquals(List.of(first, added, second), queue.getEntries());
        assertSame(plan, first.getLastPlan());
        assertNull(second.getLastPlan());
        assertSame(added, queue.getSelectedEntry());
        assertEquals(-1, queue.enqueueDraft(added, true, true));
    }

    @Test void cannotDuplicateToolUpgrade() {
        var upgrade = new ToolReplacement(first.target, second.target, ItemKey.of("test:c"), "a", "b", 2, 0);
        queue.addToolUpgrade(List.of(upgrade), null);
        var copy = queue.getSelectedEntry().previewWithCount(2);
        assertTrue(copy.isToolUpgrade());
        assertEquals(-1, queue.enqueueDraft(copy, true, true));
        assertEquals(-1, queue.enqueueDraft(copy, true));
        assertEquals(1, queue.getEntries().size());
    }
}
