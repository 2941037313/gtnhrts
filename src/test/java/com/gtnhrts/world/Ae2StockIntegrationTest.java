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

    private void read(BlockPos3 pos, Object grid, int amount, long time) {
        registry.publishNetwork(pos, grid, amount > 0 ? Map.of(iron, amount) : Map.of(), Map.of(), "", time);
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
