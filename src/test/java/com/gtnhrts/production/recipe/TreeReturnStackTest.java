package com.gtnhrts.production.recipe;

import com.gtnhrts.api.ui.RecipeTreeSelection;
import com.gtnhrts.api.ui.TreeReturnStack;
import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import com.gtnhrts.ui.planner.RtsTreeLayout;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TreeReturnStackTest {
    private final ProductionQueue queue = new ProductionQueue();
    private final TreeReturnStack<String> stack = new TreeReturnStack<>();
    private final RtsTreeLayout.Viewport view = new RtsTreeLayout.Viewport();
    private final ItemKey part = ItemKey.of("test:part");

    private void push(QueueEntry row, boolean queued) {
        stack.push(row, queued, true, true, Set.of("0/1"), view.state(), "coil");
    }

    @Test void restoresThreeLevelsIncludingDraftAndViewport() {
        queue.addManualTreeEntry(part, null, 17, "selected");
        var root = queue.getSelectedEntry().previewWithCount(17);
        root.setRoutePin(ItemKey.of("test:wire"), "wire");
        root.setRoutePin(ItemKey.of("test:old"), null);
        var powder = new QueueEntry(ItemKey.of("test:powder"), null, 6);
        var hammer = MissingMachineCraft.draft(ItemKey.of("test:hammer"));
        view.pan(-91, 17);
        view.zoomAt(1, 2, 1.3);
        var saved = view.state();
        push(root, false);
        view.pan(50, 60);
        push(powder, false);
        push(hammer, false);
        assertSame(hammer, stack.pop(queue).resolve(queue));
        assertSame(powder, stack.pop(queue).resolve(queue));
        var frame = stack.pop(queue);
        assertSame(root, frame.resolve(queue));
        assertTrue(root.isManualTree());
        assertEquals(17, root.getCount());
        assertEquals("wire", queue.getEffectivePinnedRecipes(root).get("test:wire@0"));
        assertTrue(root.clearedRouteKeys().contains("test:old@0"));
        assertEquals("selected", root.getPinnedRecipeOverride());
        assertTrue(frame.history() && frame.missingOnly());
        assertEquals(Set.of("0/1"), frame.folded());
        view.restore(frame.viewport());
        assertEquals(saved, view.state());
        assertEquals("coil", frame.context());
        assertNull(stack.pop(queue));
    }

    @Test void followsOrderIdAndSkipsDeletedOrder() {
        var first = new QueueEntry(part, null, 1);
        var second = first.previewWithCount(2);
        queue.enqueueDraft(first);
        queue.enqueueDraft(second);
        push(first, true);
        push(second, true);
        assertNull(stack.peek(queue).draft());
        queue.removeByEntryId(second.entryId);
        assertSame(first, stack.pop(queue).resolve(queue));
        assertNull(stack.pop(queue));
    }

    @Test void leavingPageOrChangingWorldDropsReferences() {
        var row = new QueueEntry(part, null, 1);
        push(row, false);
        stack.clear();
        assertNull(stack.peek(queue));
        push(row, false);
        RecipeTreeSelection.newSession();
        assertNull(stack.pop(queue));
    }

    @Test void dropsOldestAtLimit() {
        for (int i = 0; i < 30; i++) push(new QueueEntry(part, null, i + 1), false);
        for (int i = 0; i < TreeReturnStack.LIMIT; i++)
            assertEquals(30 - i, stack.pop(queue).draft().getCount());
        assertNull(stack.peek(queue));
    }
}
