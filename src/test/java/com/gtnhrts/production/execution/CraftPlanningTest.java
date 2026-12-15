package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.world.BlockPos3;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class CraftPlanningTest {
    private static final ItemKey PIPE = ItemKey.of("test:aluminium_pipe");
    private static final ItemKey PLATE = ItemKey.of("test:aluminium_plate");

    @Test void projectionUsesAvailableInventoryAndNeverRequestsAnEmptyBatch() {
        assertEquals(0, CraftPlanning.projectionBatch(1, 128, true));
        assertEquals(0, CraftPlanning.projectionBatch(0, 128, false));
        assertEquals(7, CraftPlanning.projectionBatch(7, 128, false));
        assertEquals(32, CraftPlanning.projectionBatch(64, 32, false));
    }

    @Test void invalidateBothMissingMaterialsAndNewlyAvailableIntermediates() {
        Map<ItemKey, Integer> oldStock = Map.of(PLATE, 2);
        Map<String, String> pin = Map.of("root", "table");
        assertFalse(CraftPlanning.stale(1, 1, oldStock, oldStock, pin, pin));
        assertTrue(CraftPlanning.stale(1, 2, oldStock, oldStock, pin, pin));
        assertTrue(CraftPlanning.stale(1, 1, oldStock, oldStock, pin, Map.of()));
        assertTrue(CraftPlanning.stale(1, 1, oldStock, Map.of(), pin, pin));
        assertTrue(CraftPlanning.stale(1, 1, Map.of(), oldStock, pin, pin));
    }

    @Test void failedOrderKeepsIdentityAndBaselineAfterSaveAndRetry(@TempDir Path dir) {
        ProductionQueue queue = new ProductionQueue();
        queue.addNewEntryWithPinnedRecipe(PIPE, null, 7, "grid");
        queue.addNewEntryWithPinnedRecipe(PIPE, null, 7, "machine");
        String id = queue.getEntries().get(1).entryId;
        var initial = new JobRecoveryManager.RecoverySnapshot(PIPE, 7, 10, true, List.of(), 100L,
                Map.of("pipe", "machine"), Map.of()).bind(id);
        var snap = initial.checkpoint(true, List.of(new BlockPos3(1, 2, 3)), 200L, Map.of("part", "bender"));
        var file = dir.resolve("order.properties").toFile();
        JobRecoveryManager.writeSnapshot(file, snap);
        var restored = JobRecoveryManager.readSnapshot(file);
        assertNotNull(restored);
        assertEquals(1, queue.indexOfEntryId(restored.entryId));
        assertEquals(7, restored.computeRemaining(10));
        assertEquals(4, restored.computeRemaining(13));
        assertEquals(0, restored.computeRemaining(18));
        assertEquals(1, restored.inFlightMachines.size());
        assertEquals(Map.of("part", "bender"), restored.confirmedRecipes);
        assertEquals(6, restored.forEntry(9, Map.of()).computeRemaining(13));
        queue.discardEntry(id);
        assertEquals(-1, queue.indexOfEntryId(restored.entryId));
        assertEquals(1, queue.size());
    }
}
