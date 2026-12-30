package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKey;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class Ae2StockIntegrationTest {
    private final StationRegistry registry = StationRegistry.get();
    private final BlockPos3 a = new BlockPos3(1, 64, 2);
    private final BlockPos3 b = a.offset(5, 0, 0);
    private final BlockPos3 c = a.offset(8, 0, 0);
    private final BlockPos3 wireless = WorldStation.AE2_WIRELESS_POS;
    private final ItemKey iron = ItemKey.of("minecraft:iron_ingot");
    private final ItemKey tin = ItemKey.of("test:tin");

    @BeforeEach @AfterEach void reset() {
        registry.clear();
        StorageAccessConfig.get().clearMemory();
    }

    @Test void railcraftVoidChestDestroysItemsAndCannotBeAStore() {
        String type = "mods.railcraft.common.blocks.machine.beta.TileChestVoid";
        assertFalse(StationRegistry.StorageTilePolicy.isGenericStorageClassName(type));
        assertTrue(StationRegistry.StorageTilePolicy.excluded(type + "/Railcraft:machine.beta"));
        assertTrue(StationRegistry.StorageTilePolicy.isGenericStorageClassName(type + "Other"));
    }

    @Test void installedDisksNeverAppearAsLooseStockButTheSameItemStoredNormallyDoes() {
        String type = "appeng.tile.storage.TileDrive";
        var cell = ItemKey.of("ae2fc:fluid_storage1");
        assertFalse(StationRegistry.StorageTilePolicy.isGenericStorageClassName(type));
        assertTrue(StationRegistry.StorageTilePolicy.isGenericStorageClassName("appeng.tile.storage.TileSkyChest"));
        assertTrue(StationRegistry.StorageTilePolicy.isMeDrive(type + "/appliedenergistics2:tile.BlockDrive"));
        for (var source : StorageObservation.Source.values()) {
            assertFalse(registry.cacheStorageSnapshot(a, null, Map.of(cell, 1), 9, 10, source,
                    type + "/appliedenergistics2:tile.BlockDrive", Map.of()));
        }
        assertFalse(registry.hasCachedStorage(a));
        registry.cacheStorageSnapshot(b, null, Map.of(cell, 3), 12, 11);
        assertEquals(3, registry.terminalStock().get(cell));
    }

    private void read(BlockPos3 pos, Object grid, int amount, long time) {
        registry.publishNetwork(pos, grid, amount > 0 ? Map.of(iron, amount) : Map.of(), Map.of(), "", time);
    }

    @Test void physicalAndNativeFluidCombineOnceAndInvalidationAlsoDropsEachMirrorsNativeBalance() {
        var grid = new Object();
        var water = ItemKey.fluid("water");
        var oil = ItemKey.fluid("oil");
        var counts = new java.util.LinkedHashMap<>(Map.of(water, 1000));
        var nativeOnly = Map.of(water, 144L, oil, Long.MAX_VALUE);
        StationRegistry.mergeNetworkFluids(counts, nativeOnly);
        registry.publishNetwork(a, grid, counts, Map.of(), nativeOnly, "", 5);
        registry.publishNetwork(b, grid, Map.of(water, 2), Map.of(), Map.of(water, 2L), "", 2);
        assertEquals(1144, registry.terminalStock().get(water));
        assertEquals(1_000_000_000, registry.terminalStock().get(oil));
        assertEquals(144L, registry.ae2Fluids(b).get(water));
        assertEquals(Long.MAX_VALUE, registry.ae2Fluids(a).get(oil));
        registry.publishNetwork(b, grid, Map.of(water, 1000), Map.of(), Map.of(), "", 7);
        assertTrue(registry.ae2Fluids(a).isEmpty());
        assertEquals(1000, registry.collectAvailableStock(null).get(water));
        registry.publishNetwork(a, grid, counts, Map.of(), nativeOnly, "", 8);
        registry.invalidateAe2Transfer(b);
        assertTrue(registry.ae2Fluids(a).isEmpty());
        assertTrue(registry.ae2Fluids(b).isEmpty());
        assertTrue(registry.getStorageContentsSnapshot().isEmpty());
    }

    @Test void functionalEnderFrequenciesDeduplicateOnlyWithinTheSameFrequency() {
        String name = "com.hfstudio.functionalstorage.common.tile.EnderDrawerTile#";
        registry.cacheStorageSnapshot(a, null, Map.of(iron, 21), 0, 1, StorageObservation.Source.SYNCED, name + "one", Map.of());
        registry.cacheStorageSnapshot(b, null, Map.of(iron, 21), 0, 2, StorageObservation.Source.SYNCED, name + "one", Map.of());
        registry.cacheStorageSnapshot(c, null, Map.of(iron, 21), 0, 3, StorageObservation.Source.SYNCED, name + "two", Map.of());
        assertEquals(42, registry.collectAvailableStock(null).get(iron));
        assertEquals(42, registry.terminalStock().get(iron));
        assertEquals(Set.of(a, c), registry.getFetchSnapshot(Map.of(iron, Set.of(b))).keySet());
        StorageAccessConfig.get().addBlacklistBlock(a);
        assertEquals(Set.of(c), registry.getFetchSnapshot(Map.of(iron, Set.of(b))).keySet());
    }

    @Test void guiPlannerAndWithdrawalShareTheNewestStockAndDoNotResurrectAnEmptyPeer() {
        var grid = new Object();
        read(a, grid, 80, 11);
        read(b, grid, 15, 12);
        registry.cacheStorageSnapshot(c, null, Map.of(iron, 9), 26, 14);
        assertEquals(24, registry.terminalStock().get(iron));
        assertEquals(24, registry.collectAvailableStock(null).get(iron));
        assertEquals(Set.of(b, c), registry.getStorageContentsSnapshot().keySet());
        assertEquals(15, registry.getFetchSnapshot(Map.of(iron, Set.of(b))).get(a).get(iron));
        read(b, grid, 0, 16);
        assertEquals(Map.of(iron, 9), registry.terminalStock());
        assertEquals(Map.of(iron, 9), registry.collectAvailableStock(null));
        assertEquals(Set.of(c), Set.copyOf(registry.findStoragesContaining(iron)));
    }

    @Test void matchingIndependentNetworksSumAndAnUnsettledTransferInvalidatesOnlyItsOwnGrid() {
        var grid = new Object();
        read(a, grid, 64, 1);
        read(b, grid, 64, 2);
        read(c, new Object(), 64, 3);
        assertEquals(128, registry.terminalStock().get(iron));
        registry.invalidateAe2Transfer(a);
        assertFalse(registry.hasCachedStorage(a));
        assertFalse(registry.hasCachedStorage(b));
        assertTrue(registry.hasCachedStorage(c));
        assertEquals(Map.of(iron, 64), registry.terminalStock());
    }

    @Test void interruptedWithdrawalsKeepOtherMaterialsAcrossMirrorsUntilACompleteReadback() {
        var grid = new Object();
        var oil = ItemKey.fluid("oil");
        var stock = Map.of(iron, 10, tin, 5, oil, 2000);
        registry.publishNetwork(a, grid, stock, Map.of(), Map.of(oil, 2000L), "", 1);
        registry.publishNetwork(b, grid, stock, Map.of(), Map.of(oil, 2000L), "", 2);
        read(c, new Object(), 7, 3);
        registry.reserveAe2(b, Map.of(iron, 3), false);
        registry.reserveAe2Fluid(a, oil, 500);
        assertEquals(Map.of(iron, 14, tin, 5, oil, 1500), registry.terminalStock());
        assertEquals(registry.terminalStock(), registry.collectAvailableStock(null));
        assertEquals(1500L, registry.ae2Fluids(b).get(oil));
        registry.reserveAe2(a, Map.of(iron, 9), false);
        assertEquals(7, registry.terminalStock().get(iron));
        assertEquals(5, registry.terminalStock().get(tin));
        read(b, grid, 0, 4);
        assertEquals(Map.of(iron, 7), registry.terminalStock());
    }

    @Test void wirelessSlotChangesPreserveSameLinkButReplacementOrRemovalClearsIt() {
        registry.checkWirelessLink("first");
        read(wireless, null, 7, 1);
        registry.cacheStorageSnapshot(c, null, Map.of(tin, 19), 26, 2);
        registry.checkWirelessLink(new String("first"));
        assertEquals(7, registry.terminalStock().get(iron));
        registry.checkWirelessLink("other");
        assertFalse(registry.hasCachedStorage(wireless));
        assertEquals(Map.of(tin, 19), registry.collectAvailableStock(null));
        read(wireless, null, 4, 3);
        registry.checkWirelessLink(null);
        assertFalse(registry.hasCachedStorage(wireless));
        assertEquals(Map.of(tin, 19), registry.terminalStock());
    }

    @Test void restrictedAndExhaustedEndpointsDoNotHideReadableAlternatives() {
        Object network = new Object();
        read(a, network, 12, 1);
        read(b, network, 12, 2);
        StorageAccessConfig.get().addBlacklistBlock(b);
        assertEquals(Set.of(a), registry.getStorageContentsSnapshot().keySet());
        assertTrue(registry.getFetchSnapshot(Map.of(iron, Set.of(a))).isEmpty());
    }
}
