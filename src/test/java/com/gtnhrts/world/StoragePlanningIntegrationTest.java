package com.gtnhrts.world;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StoragePlanningIntegrationTest {
    private final StationRegistry registry = StationRegistry.get();
    private final BlockPos3 a = new BlockPos3(0, 64, 0), b = a.offset(2, 0, 0);
    private final ItemKey iron = ItemKey.of("test:iron"), hammer = ItemKey.of("test:hammer");
    private final Object grid = new Object();

    @BeforeEach @AfterEach void reset() {
        registry.clear();
        StorageAccessConfig.get().clearMemory();
    }

    private void read(BlockPos3 pos, int amount, long time) {
        registry.publishNetwork(pos, grid, amount == 0 ? Map.of() : Map.of(iron, amount), Map.of(), "", time);
    }

    @Test void refreshingOnlyDurabilityAndNotQuantityInvalidatesThePlanningSnapshot() {
        registry.cacheStorageSnapshot(a, null, Map.of(hammer.withCraftUses(2), 1), 26, 1);
        var old = registry.getAvailableStockReadOnly(null);
        registry.cacheStorageSnapshot(a, null, Map.of(hammer.withCraftUses(1), 1), 26, 2);
        assertTrue(ItemKey.sameObservedStock(Map.of(hammer.withCraftUses(2), 1), old));
        assertTrue(ItemKey.sameObservedStock(Map.of(hammer.withCraftUses(1), 1), registry.collectAvailableStock(null)));
    }

    @Test void losingTheNewestEndpointCannotBringBackAlreadySpentStock() {
        read(a, 50, 1);
        read(b, 0, 2);
        assertTrue(registry.terminalStock().isEmpty());
        registry.invalidateAe2Snapshot(b);
        assertEquals(0, registry.getStoredCountIn(a, iron));
        assertTrue(registry.collectAvailableStock(null).isEmpty());
        assertTrue(registry.getFetchSnapshot(Map.of()).values().stream().allMatch(Map::isEmpty));
    }

    @Test void excludingTheLatestEndpointStillUsesTheVerifiedQuantity() {
        read(a, 64, 1);
        read(b, 5, 2);
        assertEquals(a, registry.findBestStorageForBatch(Map.of(iron, 5), Set.of(), null, Set.of(b)));
        StorageAccessConfig.get().addBlacklistBlock(b);
        assertEquals(Map.of(iron, 5), registry.terminalStock());
        assertEquals(Map.of(iron, 5), registry.collectAvailableStock(null));
        assertEquals(Map.of(a, Map.of(iron, 5)), registry.getFetchSnapshot(Map.of()));
    }

    @Test void simultaneousAndOutOfOrderSamplesAgreeForQueriesAndFallbacks() {
        read(a, 42, 20);
        read(b, 4, 20);
        assertEquals(4, registry.terminalStock().get(iron));
        read(a, 41, 19);
        assertEquals(4, registry.getStoredCountIn(a, iron));
        assertEquals(4, registry.getFetchSnapshot(Map.of(iron, Set.of(b))).get(a).get(iron));
    }

    @Test void faceChangesInToolDurabilityInvalidateStockAndThePlannerGetsTheTotal() {
        var holders = new ItemHolderStock();
        var first = Map.of(iron, 3, hammer.withCraftUses(1), 1);
        assertTrue(holders.update(a, Map.of(1, first, 2, Map.of(hammer.withCraftUses(1), 1))));
        var target = ItemKey.of("test:plate");
        var step = new RecipeStep("plate", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, 1,
                List.of(IngredientSpec.tool(List.of(hammer), "hammer"), IngredientSpec.consumed(iron, 1)),
                List.of(), false, target, 1, List.of());
        assertTrue(ProductionPlanner.plan(target, 2, holders.snapshot(a), List.of(),
                key -> key.equals(target) ? List.of(step) : List.of()).success);
        assertTrue(holders.update(a, Map.of(1, first, 2, Map.of(hammer.withCraftUses(2), 1))));
        assertTrue(ItemKey.sameObservedStock(Map.of(iron, 3, hammer.withCraftUses(3), 2), holders.snapshot(a)));
        assertFalse(holders.update(a, Map.of(1, first, 2, Map.of(hammer.withCraftUses(2), 1))));
    }
}
