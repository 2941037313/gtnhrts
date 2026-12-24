package com.gtnhrts.world;

import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.ItemFluidContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class HoloInventoryCacheTest {
    private final StationRegistry registry = StationRegistry.get();
    private final BlockPos3 chest = new BlockPos3(-495, 63, -1020);

    public static class Coord {
        public final int dim;
        public final double x, y, z;

        Coord(int dim, double x, double y, double z) {
            this.dim = dim;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    public static class OldCoord {
        public int x = -495, y = 63, z = -1020;
    }

    public static class NamedData {
        public final Object data;
        NamedData(Object data) { this.data = data; }
    }

    @BeforeEach
    @AfterEach
    void clear() {
        registry.clear();
        StorageAccessConfig.get().clearMemory();
        PassiveBlacklistStore.get().clearAllInMemory();
        ProductionLineStore.get().clearAllInMemory();
    }

    private void discoverChest() {
        // 模拟区块扫描已发现箱子，未打开 GUI，也没有任何历史库存。
        registry.registerScannedTile(WorldStation.storage(chest, "Chest"), null, chest);
    }

    @Test
    void freshLoginReadsNegativeDoubleCoordinatesWithoutOpeningChest() throws ReflectiveOperationException {
        discoverChest();
        ItemStack cells = new ItemStack(new ItemFluidContainer(0, 1000), 7, 0);
        var key = ItemKeyAdapter.fromStack(cells);
        var entries = new LinkedHashMap<Object, Object>();
        entries.put(new Object(), new NamedData(new ItemStack[]{cells}));
        entries.put(new Coord(0, -495, 63, -1020), new NamedData(new ItemStack[]{cells, null}));
        entries.put(new Coord(1, -495, 63, -1020), new NamedData(new ItemStack[0]));
        entries.put(new Coord(0, -495.25, 63, -1020), new NamedData(new ItemStack[0]));
        entries.put(new Coord(0, 88, 63, -1020), new NamedData(new ItemStack[]{cells}));
        var cache = new HoloInventoryCache(entries, Coord.class, NamedData.class);
        registry.importHoloInventoryCache(0, null, cache);
        assertEquals(1, registry.getCachedStorageCount());
        assertEquals(1, registry.getKnownFreeSlots(chest));
        assertEquals(7, registry.getStoredCountIn(chest, key));
        assertEquals(Map.of(key, 7), registry.collectAvailableStock(null));
        StorageAccessConfig.get().addBlacklistBlock(chest);
        assertTrue(registry.collectAvailableStock(null).isEmpty());
    }

    @Test
    void conflictingDoublePositionReportsAreNotCountedAsTwoInventories() throws ReflectiveOperationException {
        discoverChest();
        var entries = new LinkedHashMap<Object, Object>();
        entries.put(new Coord(0, -495, 63, -1020), new NamedData(new ItemStack[27]));
        entries.put(new Coord(0, -495, 63, -1020), new NamedData(new ItemStack[54]));
        registry.importHoloInventoryCache(0, null, new HoloInventoryCache(entries, Coord.class, NamedData.class));
        assertFalse(registry.hasCachedStorage(chest));
    }

    @Test
    void legacyIntegerPositionStillWorks() throws ReflectiveOperationException {
        discoverChest();
        var cache = new HoloInventoryCache(Map.of(new OldCoord(), new NamedData(new ItemStack[27])),
                OldCoord.class, NamedData.class);
        registry.importHoloInventoryCache(0, null, cache);
        assertTrue(registry.hasCachedStorage(chest));
        assertEquals(27, registry.getKnownFreeSlots(chest));
    }
}
