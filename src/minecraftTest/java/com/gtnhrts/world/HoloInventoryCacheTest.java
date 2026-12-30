package com.gtnhrts.world;

import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.ItemFluidContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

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

    private void importSlots(net.minecraft.world.World world, ItemStack[] stacks) throws ReflectiveOperationException {
        var cache = new HoloInventoryCache(Map.of(new OldCoord(), new NamedData(stacks)), OldCoord.class, NamedData.class);
        registry.importHoloInventoryCache(0, world, cache);
    }

    @Test void partialPageCannotReplaceTheLastTabOfADiamondCompartment() throws ReflectiveOperationException {
        discoverChest();
        var world = mock(net.minecraft.world.World.class);
        when(world.blockExists(chest.x, chest.y, chest.z)).thenReturn(true);
        var tile = new binnie.core.machines.TileEntityMachine();
        when(world.getTileEntity(chest.x, chest.y, chest.z)).thenReturn(tile);
        tile.setWorldObj(world);
        assertTrue(StationRegistry.isBinnieCompartmentTile(tile));
        importSlots(world, new ItemStack[100]);
        assertFalse(registry.hasCachedStorage(chest));
        var full = new ItemStack[400];
        full[399] = new ItemStack(new ItemFluidContainer(0, 1000), 7, 0);
        importSlots(world, full);
        assertEquals(399, registry.getKnownFreeSlots(chest));
        importSlots(world, new ItemStack[399]);
        assertEquals(7, registry.getStoredCountIn(chest, ItemKeyAdapter.fromStack(full[399])));
    }

    @Test void fullWoodAndIronInventoriesRemainImportable() throws ReflectiveOperationException {
        var world = mock(net.minecraft.world.World.class);
        when(world.blockExists(chest.x, chest.y, chest.z)).thenReturn(true);
        var iron = new net.minecraft.tileentity.TileEntityDispenser() {
            @Override public int getSizeInventory() { return 54; }
        };
        for (var tile : List.of(new net.minecraft.tileentity.TileEntityChest(), iron)) {
            registry.clear();
            discoverChest();
            when(world.getTileEntity(chest.x, chest.y, chest.z)).thenReturn(tile);
            tile.setWorldObj(world);
            int size = ((net.minecraft.inventory.IInventory) tile).getSizeInventory();
            importSlots(world, new ItemStack[size - 1]);
            assertFalse(registry.hasCachedStorage(chest));
            importSlots(world, new ItemStack[size]);
            assertEquals(size, registry.getKnownFreeSlots(chest));
        }
    }

    @Test void compactedDoubleChestIsOneHintAndCannotRefillAnEmptiedWindow() throws ReflectiveOperationException {
        discoverChest();
        var second = chest.offset(1, 0, 0);
        registry.registerScannedTile(WorldStation.storage(second, "Chest"), null, chest);
        var world = mock(net.minecraft.world.World.class);
        var block = mock(net.minecraft.block.Block.class);
        var entries = new LinkedHashMap<Object, Object>();
        var cells = new ItemStack(new ItemFluidContainer(0, 1000), 97, 0);
        for (var pos : List.of(second, chest)) {
            var tile = new net.minecraft.tileentity.TileEntityChest();
            tile.setWorldObj(world);
            when(world.blockExists(pos.x, pos.y, pos.z)).thenReturn(true);
            when(world.getBlock(pos.x, pos.y, pos.z)).thenReturn(block);
            when(world.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(tile);
            entries.put(new Coord(0, pos.x, pos.y, pos.z), new NamedData(new ItemStack[]{cells}));
        }
        var cache = new HoloInventoryCache(entries, Coord.class, NamedData.class);
        registry.importHoloInventoryCache(0, world, cache);
        assertEquals(Map.of(ItemKeyAdapter.fromStack(cells), 97), registry.collectAvailableStock(null));
        assertEquals(-1, registry.getKnownFreeSlots(chest));
        var observation = registry.observation(chest);
        assertFalse(observation.complete());
        assertTrue(registry.needsStorageInspection(chest));
        registry.importHoloInventoryCache(0, world, cache);
        assertSame(observation, registry.observation(chest), "A renderer cache hit cannot renew a sample");
        registry.cacheStorageSnapshot(chest, second, Map.of(), 54, System.currentTimeMillis());
        entries.put(new Coord(0, second.x, second.y, second.z), new NamedData(new ItemStack[]{cells}));
        registry.importHoloInventoryCache(0, world, cache);
        assertTrue(registry.collectAvailableStock(null).isEmpty());
        assertEquals(StationRegistry.Confidence.CONFLICT, registry.storageEvidence(second).confidence());
        assertFalse(registry.storageDetails(chest, chest).confirmedEmpty());
        registry.cacheStorageSnapshot(chest, second, Map.of(), 54, System.currentTimeMillis());
        assertEquals(StationRegistry.Confidence.CONFIRMED, registry.storageEvidence(second).confidence());
        registry.expireReadings(second::equals);
        assertTrue(registry.needsStorageInspection(chest), "Unloading one half expires both");
    }

    @Test void lossOfLocalAccessDowngradesBothHalvesButCannotInvalidateANewerReceipt() {
        discoverChest();
        var right = chest.offset(1, 0, 0);
        registry.registerScannedTile(WorldStation.storage(right, "Chest"), null, chest);
        StorageAccessConfig.get().rememberChestPartner(chest, right);
        registry.cacheStorageSnapshot(chest, right, Map.of(), 54, System.currentTimeMillis(),
                StorageObservation.Source.LOCAL, "", Map.of());
        var pending = registry.observation(chest);
        assertTrue(registry.storageDetails(chest, chest).confirmedEmpty());
        registry.localUnavailable(chest, pending);
        assertFalse(registry.storageDetails(chest, chest).confirmedEmpty());
        assertEquals(StationRegistry.Confidence.HISTORICAL, registry.storageEvidence(right).confidence());
        registry.cacheStorageSnapshot(chest, right, Map.of(), 54, System.currentTimeMillis());
        registry.localUnavailable(chest, pending);
        assertTrue(registry.storageDetails(chest, chest).confirmedEmpty());
        assertEquals(StationRegistry.Confidence.CONFIRMED, registry.storageEvidence(right).confidence());
    }

    @Test void sparseSingleChestProvidesCountsButNoFreeSlotsOrEmptyConfirmation() throws ReflectiveOperationException {
        discoverChest();
        var world = mock(net.minecraft.world.World.class);
        var tile = new net.minecraft.tileentity.TileEntityChest();
        tile.setWorldObj(world);
        when(world.blockExists(chest.x, chest.y, chest.z)).thenReturn(true);
        when(world.getTileEntity(chest.x, chest.y, chest.z)).thenReturn(tile);
        var stack = new ItemStack(new ItemFluidContainer(0, 1000), 6, 0);
        importSlots(world, new ItemStack[]{stack});
        importSlots(world, new ItemStack[0]);
        assertEquals(6, registry.getStoredCountIn(chest, ItemKeyAdapter.fromStack(stack)));
        assertEquals(-1, registry.getKnownFreeSlots(chest));
        assertTrue(registry.storageDetails(chest, chest).partial());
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
