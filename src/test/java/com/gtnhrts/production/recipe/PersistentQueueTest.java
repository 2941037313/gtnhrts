package com.gtnhrts.production.recipe;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PersistentQueueTest {
    @TempDir Path folder;

    @Test void retainsEntryIdentityAndRouteWithoutMergingOrReplayingPlans() {
        var queue = new ProductionQueue();
        var world = folder.resolve("one.json").toFile();
        queue.useQueueWorld(world);
        var part = new ItemKey("test:part", 2, "部件", Set.of("component"));
        queue.addNewEntryWithPinnedRecipe(part, null, 4, "machine");
        queue.addManualTreeEntry(part, null, 7, "route");
        var manual = queue.getSelectedEntry();
        manual.setRoutePin(ItemKey.fluid("water"), "well");
        queue.flushQueue();
        var restored = new ProductionQueue();
        restored.useQueueWorld(world);
        assertEquals(2, restored.size());
        var row = restored.getSelectedEntry();
        assertEquals(manual.entryId, row.entryId);
        assertEquals(7, row.getCount());
        assertTrue(row.isManualTree());
        assertTrue(row.hasRoutePin(ItemKey.fluid("water")));
        assertTrue(row.target.hasOreTag("component"));
        assertEquals("machine", restored.getEntries().get(0).getPinnedRecipeOverride());
        assertEquals("machine", restored.recipeForRepeat(restored.getEntries().get(0)));
        assertEquals("route", restored.recipeForRepeat(row));
        row.setRoutePin(part, "replacement");
        assertEquals("replacement", restored.recipeForRepeat(row));
        row.setRoutePin(part, null);
        assertNull(restored.recipeForRepeat(row));
        assertNull(row.getLastPlan());
        restored.removeByEntryId(row.entryId);
        var next = new ProductionQueue();
        next.useQueueWorld(world);
        assertEquals(1, next.size());
        next.clear();
        next.useQueueWorld(null);
        next.useQueueWorld(world);
        assertTrue(next.isEmpty());
    }

    @Test void disconnectAndWorldSwitchKeepMeltAndOtherOrdersSeparate() {
        var q = new ProductionQueue();
        var a = folder.resolve("one.json").toFile();
        var b = folder.resolve("two.json").toFile();
        var key = ItemKey.fromCanonicalKey("ticfluid:iron.molten@0");
        q.useQueueWorld(a);
        q.addOrIncrement(key, null, 14400);
        q.useQueueWorld(b);
        assertTrue(q.isEmpty());
        q.addOrIncrement(ItemKey.of("test:other"), null, 2);
        q.useQueueWorld(null);
        assertTrue(q.isEmpty());
        q.useQueueWorld(a);
        assertEquals(1, q.size());
        assertTrue(q.getSelectedEntry().target.isSmelteryFluid());
        assertEquals(14400, q.getSelectedEntry().getCount());
    }
}
