package com.gtnhrts.world;

import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.StorageObservation.Source;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class StorageDetailsTest {
    private final StationRegistry registry = StationRegistry.get();
    private final StorageAccessConfig access = StorageAccessConfig.get();
    private final ProductionLineStore lines = ProductionLineStore.get();
    private final BlockPos3 a = new BlockPos3(8, 64, 8);
    private final BlockPos3 b = a.offset(1, 0, 0);
    private final BlockPos3 c = a.offset(4, 0, 0);
    private final ItemKey iron = ItemKey.of("minecraft:iron_ingot");
    private final ItemKey water = ItemKey.fluid("water");

    @BeforeEach @AfterEach
    void reset() {
        registry.clear();
        lines.clearAllInMemory();
        PassiveBlacklistStore.get().clearAllInMemory();
        access.initializeWorkRange(false);
        access.clearMemory();
    }

    @Test
    void neverInspectedStaleAndUnverifiedEmptyReadingsAreNotConfirmedEmpty() {
        assertFalse(registry.storageDetails(a, a).confirmedEmpty());
        assertFalse(registry.hasCachedStorage(a));
        long now = System.currentTimeMillis();
        for (var source : List.of(Source.TILE, Source.LEGACY)) {
            registry.clear();
            registry.cacheStorageSnapshot(a, null, Map.of(), 0, now, source, "tank", Map.of());
            assertFalse(registry.storageDetails(a, a).confirmedEmpty());
        }
        for (var source : List.of(Source.WINDOW, Source.SYNCED)) {
            for (long unconfirmed : List.of(0L, now - 61_000L)) {
                registry.cacheStorageSnapshot(a, null, Map.of(), 0, unconfirmed, source, "tank", Map.of());
                assertFalse(registry.storageDetails(a, a).confirmedEmpty());
            }
            registry.cacheStorageSnapshot(a, null, Map.of(), 0, now, source, "tank", Map.of());
            assertTrue(registry.storageDetails(a, a).confirmedEmpty());
        }
    }

    @Test
    void hologramNeedsAFreshCompleteSlotListToConfirmAnEmptyChest() {
        long now = System.currentTimeMillis();
        registry.cacheStorageSnapshot(a, null, Map.of(), -1, now, Source.HOLO, "Chest", Map.of(), false);
        assertFalse(registry.storageDetails(a, a).confirmedEmpty());
        registry.cacheStorageSnapshot(a, null, Map.of(iron, 8), 26, now, Source.HOLO, "Chest", Map.of(), true);
        registry.cacheStorageSnapshot(a, null, Map.of(), -1, now, Source.HOLO, "Chest", Map.of(), false);
        assertEquals(Map.of(iron, 8), registry.storageDetails(a, a).contents());
        assertFalse(registry.storageDetails(a, a).confirmedEmpty());
        registry.cacheStorageSnapshot(a, null, Map.of(), 27, now, Source.HOLO, "Chest", Map.of(), true);
        assertTrue(registry.storageDetails(a, a).confirmedEmpty());
        registry.clear();
        registry.cacheStorageSnapshot(a, null, Map.of(), 27, now - 61_000L, Source.HOLO, "Chest", Map.of(), true);
        assertFalse(registry.storageDetails(a, a).confirmedEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    void liveBackpackContentsNeedNoWindowButDiskOrMissingRecordsCannotConfirmEmpty()
            throws ReflectiveOperationException {
        var field = StationRegistry.class.getDeclaredField("observations");
        field.setAccessible(true);
        var observations = (Map<BlockPos3, StorageObservation>) field.get(registry);
        long now = System.currentTimeMillis();
        var bag = new BlockPos3(1, WorldStation.VIRTUAL_BACKPACK_Y, 5);
        registry.cacheStorageSnapshot(bag, null, Map.of(iron, 3), 1, now);
        observations.remove(bag); // 随身背包直接从 NBT 写入原有库存与时间表。
        assertEquals(Map.of(iron, 3), registry.storageDetails(bag, a).contents());
        registry.cacheStorageSnapshot(bag, null, Map.of(), 2, now);
        observations.remove(bag);
        assertFalse(registry.storageDetails(bag, a).confirmedEmpty());
        registry.cacheStorageSnapshot(a, null, Map.of(), 27, now);
        observations.put(a, new StorageObservation(Source.WINDOW, "old", null, true));
        assertTrue(registry.storageDetails(a, a).historical());
        assertFalse(registry.storageDetails(a, a).confirmedEmpty());
    }

    @Test
    void unknownReadCannotConfirmEmptyOrChangeInspectionAndQuantityPolicy() {
        long now = System.currentTimeMillis();
        registry.cacheStorageSnapshot(a, null, Map.of(), 0, now, Source.SYNCED, "tank", Map.of(), false);
        var before = registry.getStorageContentsSnapshot();
        assertFalse(registry.storageDetails(a, a).confirmedEmpty());
        assertFalse(registry.needsStorageInspection(a));
        registry.cacheStorageSnapshot(a, null, Map.of(), 0, now, Source.SYNCED, "tank", Map.of(), true);
        assertTrue(registry.storageDetails(a, a).confirmedEmpty());
        assertFalse(registry.needsStorageInspection(a));
        assertEquals(before, registry.getStorageContentsSnapshot());
        registry.cacheStorageSnapshot(a, null, Map.of(iron, 128), 0, now, Source.SYNCED, "drawer", Map.of(), false);
        assertTrue(registry.storageDetails(a, a).partial());
    }

    @Test
    void tankAndDrawerContentsRemainReadOnlyAndNeverLeakAcrossPermissionsOrWorlds() {
        registry.cacheStorageSnapshot(a, null, Map.of(water, 144_000), 0, 0, Source.TILE, "gt tank", Map.of());
        var old = registry.storageDetails(a, a);
        assertTrue(old.historical());
        assertEquals(Map.of(water, 144_000), old.contents());
        assertThrows(UnsupportedOperationException.class, () -> old.contents().clear());
        registry.cacheStorageSnapshot(a, null, Map.of(iron, 4096), 0, System.currentTimeMillis(),
                Source.SYNCED, "drawer", Map.of());
        assertEquals(Map.of(iron, 4096), registry.storageDetails(a, a).contents());
        access.setTransferMode(a, StorageAccessConfig.TransferMode.DEPOSIT_ONLY);
        var blocked = registry.storageDetails(a, a);
        assertTrue(blocked.restricted());
        assertTrue(blocked.contents().isEmpty());
        assertFalse(blocked.confirmedEmpty());
        access.ensureLoadedFor("other", 3);
        assertTrue(registry.storageDetails(a, a).contents().isEmpty());
        assertFalse(registry.storageDetails(a, a).confirmedEmpty());
    }

    @Test
    void fluidGridSkipsMixedAndNetworkStockAndHonorsReadAccessAndWorldChanges() {
        long now = System.currentTimeMillis();
        registry.cacheStorageSnapshot(a, null, Map.of(water, 1000, iron, 1), 0, now, Source.TILE, "mixed", Map.of());
        assertTrue(registry.singleFluidDetails(a, a).contents().isEmpty());
        registry.cacheStorageSnapshot(a, null, Map.of(water, 1000), 9999, now, Source.WINDOW, "network", Map.of());
        assertTrue(registry.singleFluidDetails(a, a).contents().isEmpty());
        registry.cacheStorageSnapshot(a, null, Map.of(water, 1000), 0, now, Source.WINDOW, "tank", Map.of());
        assertEquals(Map.of(water, 1000), registry.singleFluidDetails(a, a).contents());
        access.setTransferMode(a, StorageAccessConfig.TransferMode.DEPOSIT_ONLY);
        assertTrue(registry.singleFluidDetails(a, a).contents().isEmpty());
        access.ensureLoadedFor("other", 3);
        assertTrue(registry.singleFluidDetails(a, a).contents().isEmpty());
    }

    @Test
    void largeTankReadingIsOnlyForDisplayAndIsReplacedOnEveryObservation() {
        int limit = 10_000_000;
        long now = System.currentTimeMillis();
        var raw = Map.of(water, limit);
        for (int litres : List.of(limit, Integer.MAX_VALUE, 38_123_456)) {
            boolean changed = registry.cacheStorageSnapshot(a, null, raw, 0, now, Source.WINDOW, "tank", Map.of(),
                    true, litres);
            assertEquals(litres == limit, changed, "only the first reading changes planner stock");
            var details = registry.storageDetails(a, a);
            assertEquals(litres, details.contents().get(water));
            assertEquals(details, registry.singleFluidDetails(a, a));
            assertFalse(details.lowerBound());
            assertEquals(limit, registry.getStorageContentsSnapshot().get(a).get(water));
        }
        registry.cacheStorageSnapshot(a, null, raw, 0, now, Source.WINDOW, "tank", Map.of());
        assertTrue(registry.storageDetails(a, a).lowerBound());
        assertEquals(raw, registry.storageDetails(a, a).contents());
        registry.cacheStorageSnapshot(a, null, raw, 0, now, Source.TILE, "tank", Map.of(), true, 17_000_000);
        assertEquals(17_000_000, registry.storageDetails(a, a).contents().get(water));
        registry.cacheStorageSnapshot(a, null, Map.of(water, 255), 0, now, Source.WINDOW, "tank", Map.of());
        assertEquals(Map.of(water, 255), registry.storageDetails(a, a).contents());
        assertFalse(registry.storageDetails(a, a).lowerBound());
        var oil = ItemKey.fluid("oil");
        registry.cacheStorageSnapshot(a, null, Map.of(oil, limit), 0, now, Source.WINDOW, "tank", Map.of(),
                true, 90_123_456);
        assertEquals(Map.of(oil, 90_123_456), registry.storageDetails(a, a).contents());
        registry.cacheStorageSnapshot(a, null, Map.of(), 0, now, Source.WINDOW, "tank", Map.of());
        var emptied = registry.storageDetails(a, a);
        assertTrue(emptied.confirmedEmpty());
        assertFalse(emptied.lowerBound());
        assertTrue(emptied.contents().isEmpty());
    }

    @Test
    void mismatchedOrHistoricalCappedValuesAreNeverDisplayedAsAPriorExactValue() {
        long now = System.currentTimeMillis();
        var raw = new java.util.LinkedHashMap<>(Map.of(water, 10_000_000));
        registry.cacheStorageSnapshot(a, null, raw, 0, now, Source.SYNCED, "tank", Map.of(), true, 42_000_000);
        raw.put(water, 75);
        assertEquals(Map.of(water, 75), registry.storageDetails(a, a).contents());
        raw.clear();
        var oil = ItemKey.fluid("oil");
        raw.put(oil, 10_000_000);
        assertEquals(Map.of(oil, 10_000_000), registry.storageDetails(a, a).contents());
        assertTrue(registry.storageDetails(a, a).lowerBound());
        registry.cacheStorageSnapshot(a, null, Map.of(water, 10_000_000), 0, now, Source.LEGACY, "tank", Map.of());
        assertTrue(registry.storageDetails(a, a).historical());
        assertTrue(registry.storageDetails(a, a).lowerBound());
        registry.publishNetwork(b, new Object(), Map.of(water, 1_000_000_000), Map.of(), "", now);
        assertTrue(registry.storageDetails(b, a).lowerBound());
        registry.publishNetwork(b, new Object(), Map.of(water, 10_000_000), Map.of(), "", now);
        assertFalse(registry.storageDetails(b, a).lowerBound());
    }

    @Test
    void aDoubleChestPlaceholderIsNotAnEmptyChestAndAChangedPairCannotBorrowItsStock() {
        access.rememberChestPartner(a, b);
        long now = System.currentTimeMillis();
        registry.cacheStorageSnapshot(a, b, Map.of(iron, 9), 53, now);
        assertEquals(Map.of(iron, 9), registry.storageDetails(b, a).contents());
        assertFalse(registry.storageDetails(b, a).confirmedEmpty());
        registry.cacheStorageSnapshot(b, a, Map.of(), 54, now);
        assertTrue(registry.storageDetails(a, a).confirmedEmpty());
        access.rememberChestPartner(a, null);
        assertFalse(registry.storageDetails(a, a).confirmedEmpty());
        assertFalse(registry.storageDetails(b, a).confirmedEmpty());
    }

    @Test
    void gridIdentityAndDrawerFrequencySelectCurrentContentsWithoutMergingDifferentNetworks() {
        long now = System.currentTimeMillis();
        Object grid = new Object();
        registry.publishNetwork(a, grid, Map.of(water, 4000), Map.of(), "", now - 3000);
        registry.publishNetwork(b, grid, Map.of(), Map.of(), "", now - 1000);
        registry.publishNetwork(c, new Object(), Map.of(water, 4000), Map.of(), "", now);
        assertTrue(registry.storageDetails(a, a).confirmedEmpty());
        assertEquals(Map.of(water, 4000), registry.storageDetails(c, a).contents());
        registry.publishNetwork(b, null, Map.of(), Map.of(), "", now);
        assertFalse(registry.storageDetails(b, a).confirmedEmpty());

        String drawer = "com.hfstudio.functionalstorage.common.tile.EnderDrawerTile#";
        registry.cacheStorageSnapshot(a, null, Map.of(), 0, now - 3000, Source.SYNCED, drawer + "1", Map.of());
        registry.cacheStorageSnapshot(b, null, Map.of(iron, 42), 0, now - 1000, Source.SYNCED, drawer + "1", Map.of());
        registry.cacheStorageSnapshot(c, null, Map.of(), 0, now, Source.SYNCED, drawer + "2", Map.of());
        assertEquals(Map.of(iron, 42), registry.storageDetails(a, a).contents());
        assertTrue(registry.storageDetails(c, a).confirmedEmpty());
        registry.cacheStorageSnapshot(a, null, Map.of(), 0, now - 1000, Source.SYNCED, drawer + "1", Map.of());
        assertFalse(registry.storageDetails(a, a).confirmedEmpty(), "conflicting simultaneous reads");
    }

    @Test
    void anUnrestrictedAliasCannotRevealAProtectedGridObservation() {
        Object grid = new Object();
        long now = System.currentTimeMillis();
        registry.publishNetwork(a, grid, Map.of(), Map.of(), "", now - 1000);
        registry.publishNetwork(b, grid, Map.of(iron, 17), Map.of(), "", now);
        access.addBlacklistBlock(b);
        var view = registry.storageDetails(a, a);
        assertTrue(view.restricted());
        assertTrue(view.contents().isEmpty());
        assertFalse(view.confirmedEmpty());
        registry.publishNetwork(a, grid, Map.of(), Map.of(), "", now);
        registry.publishNetwork(b, grid, Map.of(iron, 99), Map.of(), "", now);
        assertTrue(registry.storageDetails(a, a).restricted(), "protected tied publication");
        assertTrue(registry.storageDetails(a, a).contents().isEmpty());
        registry.publishNetwork(a, grid, Map.of(iron, 5), Map.of(), "", now + 1);
        assertEquals(Map.of(iron, 5), registry.storageDetails(a, a).contents());
    }

    @Test
    void passiveTanksNeverExposeHiddenItemsOrClaimFilteredEmpty() {
        long now = System.currentTimeMillis();
        var port = new ProductionLine.PortBinding(a, ProductionLine.PortRole.OUTPUT_PORT,
                Set.of(water.canonicalKey()), "水", true);
        lines.putLine(ProductionLine.passive("restricted", "输出", null, List.of(port), List.of(water)));
        assertFalse(access.isStorageWritable(a, a));
        registry.cacheStorageSnapshot(a, null, Map.of(water, 8000, iron, 8), 3, now);
        var some = registry.storageDetails(a, a);
        assertTrue(some.partial());
        assertEquals(Map.of(water, 8000), some.contents());
        registry.cacheStorageSnapshot(a, null, Map.of(iron, 8), 4, now);
        var none = registry.storageDetails(a, a);
        assertTrue(none.partial());
        assertTrue(none.contents().isEmpty());
        assertFalse(none.confirmedEmpty());
        access.addBlacklistBlock(a);
        assertTrue(registry.storageDetails(a, a).restricted());
    }
}
