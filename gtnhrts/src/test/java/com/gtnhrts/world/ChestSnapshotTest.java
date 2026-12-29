package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ChestSnapshotTest {
    private final StationRegistry registry = StationRegistry.get();
    private final BlockPos3 a = new BlockPos3(10, 63, -2);
    private final BlockPos3 b = a.offset(1, 0, 0);
    private final BlockPos3 c = b.offset(1, 0, 0);
    private final BlockPos3 d = c.offset(1, 0, 0);
    private final ItemKey iron = ItemKey.of("minecraft:iron_ingot");
    private final ItemKey tin = ItemKey.of("test:tin");
    private final Object normal = new Object();
    private final Object trapped = new Object();

    @BeforeEach
    @AfterEach
    void reset() {
        registry.clear();
        StorageAccessConfig.get().clearMemory();
    }

    private void open(Map<BlockPos3, Object> blocks, BlockPos3 pos, ItemKey item, int amount) {
        BlockPos3 paired = StationRegistry.DoubleChestPolicy.partner(pos, blocks.get(pos), blocks::get);
        registry.cacheStorageSnapshot(pos, paired, Map.of(item, amount), paired == null ? 26 : 53, 1000);
    }

    @Test
    void activeMeMirrorsDoNotDoubleAvailableStockOrLoseTheFallbackTerminal() {
        var stock = new java.util.LinkedHashMap<ItemKey, Integer>();
        for (int i = 0; i < 9; i++) stock.put(ItemKey.of("test:ore", i, "Ore"), i + 1);
        stock.put(iron, 18);
        registry.cacheStorageSnapshot(a, null, new java.util.LinkedHashMap<>(stock), 9999, 1000);
        stock.put(iron, 17);
        registry.cacheStorageSnapshot(b, null, stock, 9999, 1200);
        registry.cacheStorageSnapshot(c, null, Map.of(iron, 5), 26, 1500);
        assertEquals(22, registry.collectAvailableStock(null).get(iron));
        assertEquals(java.util.Set.of(b, c), registry.getStorageContentsSnapshot().keySet());
        assertEquals(java.util.Set.of(a, c), registry.getFetchSnapshot(Map.of(iron, java.util.Set.of(b))).keySet());
        assertEquals(18, registry.getStoredCountIn(a, iron));
        assertEquals(java.util.Set.of(b, c), java.util.Set.copyOf(registry.findStoragesContaining(iron)));
    }

    @Test
    void openingEitherHalfNeverBlanksTheOtherAdjacentDoubleChest() {
        Map<BlockPos3, Object> blocks = Map.of(a, normal, b, normal, c, trapped, d, trapped);
        open(blocks, a, iron, 12);
        open(blocks, c, tin, 7);
        open(blocks, b, iron, 12);
        assertEquals(7, registry.getStoredCountIn(c, tin));
        open(blocks, d, tin, 6);
        open(blocks, c, tin, 6);
        assertEquals(12, registry.getStoredCountIn(b, iron));
        assertEquals(0, registry.getStoredCountIn(a, iron));
        assertEquals(0, registry.getStoredCountIn(d, tin));
        assertTrue(registry.hasCachedStorage(a));
        assertTrue(registry.hasCachedStorage(d));
        assertEquals(Map.of(iron, 12, tin, 6), registry.collectAvailableStock(null));
    }

    @Test
    void adjoiningSinglesAndStackedChestsRemainIndependent() {
        Map<BlockPos3, Object> blocks = Map.of(a, trapped, b, normal, a.offset(0, 1, 0), trapped);
        assertNull(StationRegistry.DoubleChestPolicy.partner(a, trapped, blocks::get));
        assertNull(StationRegistry.DoubleChestPolicy.partner(b, normal, blocks::get));
        open(blocks, a, iron, 1);
        open(blocks, b, iron, 9);
        assertEquals(10, registry.collectAvailableStock(null).get(iron));
    }

    @Test
    void perpendicularPairIgnoresSideNeighborAndKeepsItsRestrictionsSeparate() {
        BlockPos3 second = a.offset(0, 0, -1);
        Map<BlockPos3, Object> blocks = Map.of(a, trapped, b, normal, second, trapped);
        BlockPos3 pair = StationRegistry.DoubleChestPolicy.partner(a, trapped, blocks::get);
        assertEquals(second, pair);
        StorageAccessConfig config = StorageAccessConfig.get();
        config.rememberChestPartner(a, pair);
        config.addBlacklistBlock(second);
        assertFalse(config.isStorageReadable(a, a));
        assertTrue(config.isStorageReadable(b, a));
    }

    @Test
    void legacyMirroredEmptyEntriesCanBeIndexedAgain() {
        var slots = Map.of(a, 42, b, 42, c, 42, d, 22);
        assertTrue(StorageCacheStore.needsChestRescan(c, 42, slots));
        assertFalse(StorageCacheStore.needsChestRescan(d, 22, slots));
        assertFalse(StorageCacheStore.needsChestRescan(c, 42, Map.of()));
    }

    @Test
    void movedBackpackExpiresEvenWhenStationListWasClearedBeforeRefresh() {
        BlockPos3 stale = new BlockPos3(6, WorldStation.VIRTUAL_BACKPACK_Y, 0);
        BlockPos3 live = new BlockPos3(8, WorldStation.VIRTUAL_BACKPACK_Y, 0);
        var stock = new java.util.HashMap<>(Map.of(stale, 100, live, 20, a, 1));
        var capacity = new java.util.HashMap<>(Map.of(stale, 3, a, 2));
        assertTrue(StationRegistry.pruneBackpacks(java.util.Set.of(live), new java.util.HashMap<>(), stock, capacity));
        assertEquals(Map.of(live, 20, a, 1), stock);
        assertEquals(Map.of(a, 2), capacity);
        assertFalse(StationRegistry.pruneBackpacks(java.util.Set.of(live), stock, capacity));
    }
}
