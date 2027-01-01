package com.gtnhrts.world;

import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.StorageObservation.Source;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileOutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StorageObservationTest {
    private final StationRegistry registry = StationRegistry.get();
    private final BlockPos3 a = new BlockPos3(14, 64, 2);
    private final BlockPos3 b = a.offset(1, 0, 0);
    private final BlockPos3 c = b.offset(1, 0, 0);
    private final ItemKey iron = ItemKey.of("minecraft:iron_ingot");

    @Test void remoteRefreshKeepsUnreportedItemsAndNeverReplaysOlderCounts() {
        var gold = ItemKey.of("minecraft:gold_ingot");
        long now = System.currentTimeMillis();
        registry.registerScannedTile(WorldStation.storage(a, "Chest"), null, a);
        registry.cacheStorageSnapshot(a, null, Map.of(iron, 64, gold, 15), 25, now - 90_000);
        assertEquals(64, registry.terminalStock().get(iron));
        assertTrue(registry.needsStorageInspection(a));
        registry.cacheStorageSnapshot(a, null, Map.of(iron, 22), -1, now - 50, Source.WAILA, "Chest", Map.of(), false);
        assertEquals(Map.of(iron, 22, gold, 15), registry.terminalStock());
        assertFalse(registry.storageEvidence(a).complete());
        registry.cacheStorageSnapshot(a, null, Map.of(iron, 8), 26, now - 10);
        registry.cacheStorageSnapshot(a, null, Map.of(iron, 22), -1, now - 30, Source.WAILA, "Chest", Map.of(), false);
        assertEquals(Map.of(iron, 8), registry.terminalStock());
        registry.cacheStorageSnapshot(a, null, Map.of(), 27, now, Source.WAILA, "Chest", Map.of(), true);
        assertTrue(registry.terminalStock().isEmpty());
        assertEquals(1, registry.planStorageInspection(null, a).current().size());
        assertTrue(registry.planStorageInspection(null, a).targets().isEmpty());
    }

    @Test void aFreshSingleTankReportReplacesOldLiquidAndMissingFieldsKeepTheLastCount() {
        var tile = mock(gregtech.api.metatileentity.BaseMetaTileEntity.class);
        var oxygen = ItemKey.fluid("oxygen");
        long now = System.currentTimeMillis();
        registry.cacheStorageSnapshot(a, null, Map.of(ItemKey.fluid("water"), 16000), 0, now - 90_000);
        registry.acceptWailaStorage(a, tile, List.of(), List.of(new MachineReading.Content(oxygen, 11716, 16000)), now - 20, true);
        registry.acceptWailaStorage(a, tile, List.of(), List.of(), now - 10, false);
        assertEquals(Map.of(oxygen, 11716), registry.terminalStock());
        registry.acceptRemoteTank(a, tile, List.of(), now);
        assertTrue(registry.terminalStock().isEmpty());
        assertEquals("MTEGUI", registry.storageEvidence(a).source());
    }

    @Test void lostWindowHidesBothFormsOfTheCellButKeepsOtherItemsAndThePairedSource() {
        var cell = ItemKey.of("test:filled_cell");
        var fluid = ItemKey.fluid("water");
        registry.cacheStorageSnapshot(a, b, Map.of(iron, 30, cell, 4, fluid, 4000), 51, System.currentTimeMillis());
        registry.quarantine(b, Set.of(cell, fluid));
        assertEquals(Map.of(iron, 30), registry.terminalStock());
        assertTrue(registry.needsStorageInspection(a));
        assertTrue(registry.needsStorageInspection(b));
        registry.cacheStorageSnapshot(b, a, Map.of(iron, 22, cell, 1, fluid, 1000), 51, System.currentTimeMillis());
        assertEquals(Map.of(iron, 22, cell, 1, fluid, 1000), registry.terminalStock());
        registry.invalidateStorageSnapshot(a);
        assertTrue(registry.terminalStock().isEmpty());
    }

    @Test void movementHintsSurviveReloadWithoutRestoringInventoryOrMatchingAnotherMachine(@TempDir File dir) {
        var file = new File(dir, "player_d0.dat");
        var places = new MaterialLocations();
        var press = WorldStation.gtMachine(a, "press", "Press", 1, 3, -1);
        places.note(a, iron, MaterialLocations.identity(press), 640);
        places.note(b, iron, "", 57);
        places.note(b, iron, "", -57);
        places.output(press, iron, Set.of(b), true);
        assertTrue(StorageCacheStore.saveToFile(file, Map.of(), Map.of(), Map.of(), Map.of(), null, places));
        var restored = new MaterialLocations();
        var contents = new LinkedHashMap<BlockPos3, Map<ItemKey, Integer>>();
        StorageCacheStore.loadFromFile(file, contents, new LinkedHashMap<>(), new LinkedHashMap<>(),
                new LinkedHashMap<>(), null, restored);
        assertTrue(contents.isEmpty());
        assertEquals(Set.of(b), restored.storage(Set.of(iron)));
        assertEquals(Set.of(iron), restored.wanted(press, Set.of(iron)));
        assertTrue(restored.loaded(press, Set.of(iron)));
        assertTrue(restored.pending(press, iron));
        assertEquals(Set.of(b), restored.pending(Set.of(iron), Set.of(), false));
        assertTrue(restored.pending(Set.of(iron), Set.of(a), false).isEmpty());
        restored.inspected(a, iron);
        assertFalse(restored.pending(press, iron));
        assertEquals(Set.of(b), restored.pending(Set.of(iron), Set.of(), false));
        restored.inspected(b, null);
        assertTrue(restored.pending(Set.of(iron), Set.of(), false).isEmpty());
        restored.note(a, iron, MaterialLocations.identity(press), -13);
        assertFalse(restored.loaded(press, Set.of(iron)));
        assertTrue(restored.wanted(WorldStation.gtMachine(a, "lathe", "Lathe", 1, 8, -1), Set.of(iron)).isEmpty());
    }

    @Test void fetchViewIsSharedUntilStorageOrAccessChangesAndExclusionsDoNotReplaceIt() {
        registry.cacheStorageSnapshot(a, null, Map.of(iron, 7), 26, 100);
        var first = registry.getStorageContentsSnapshot();
        assertEquals(7, first.get(a).get(iron));
        assertSame(first, registry.getFetchSnapshot(null));
        assertSame(first, registry.getFetchSnapshot(Map.of()));
        assertNotSame(first, registry.getFetchSnapshot(Map.of(iron, java.util.Set.of(a))));
        assertSame(first, registry.getStorageContentsSnapshot());
        registry.cacheStorageSnapshot(a, null, Map.of(iron, 2), 26, 101);
        var updated = registry.getStorageContentsSnapshot();
        assertEquals(2, updated.get(a).get(iron));
        assertEquals(7, first.get(a).get(iron));
        StorageAccessConfig.get().clearMemory();
        assertNotSame(updated, registry.getStorageContentsSnapshot());
        registry.invalidateStorageSnapshot(a);
        assertFalse(registry.getStorageContentsSnapshot().containsKey(a));
    }

    @Test void restoredNetworkFeedsPreviewOnceAndRequiresMatchingWirelessLink(@TempDir File dir) {
        var file = new File(dir, "network.dat");
        var radio = WorldStation.AE2_WIRELESS_POS;
        var fluid = ItemKey.fluid("water", "Water");
        var items = Map.of(iron, 13, fluid, 8000);
        var grid = new Object();
        var saved = new StorageCacheStore.Networks(Map.of(a, grid, b, grid, radio, grid),
                Map.of(a, Map.of(fluid, 8000L), radio, Map.of(fluid, 8000L)));
        saved.wireless = "matched";
        assertTrue(StorageCacheStore.saveToFile(file, Map.of(a, items, b, items, radio, items),
                Map.of(a, 9999, b, 9999, radio, 9999), Map.of(), Map.of(), saved));
        var loaded = new StorageCacheStore.Networks(new LinkedHashMap<>(), new LinkedHashMap<>());
        var contents = new LinkedHashMap<BlockPos3, Map<ItemKey, Integer>>();
        var slots = new LinkedHashMap<BlockPos3, Integer>();
        var times = new LinkedHashMap<BlockPos3, Long>();
        var states = new LinkedHashMap<BlockPos3, StorageObservation>();
        assertEquals(2, StorageCacheStore.loadFromFile(file, contents, slots, times, states, loaded));
        assertFalse(contents.containsKey(radio));
        assertEquals(items, contents.get(a));
        assertEquals(8000L, loaded.fluids.get(a).get(fluid));
        assertTrue(loaded.attach("matched", contents, slots, times, states));
        assertSame(loaded.grids.get(a), loaded.grids.get(b));
        assertSame(loaded.grids.get(a), loaded.grids.get(radio));
        var views = contents.entrySet().stream().map(e -> new Ae2MirrorPolicy.View(e.getKey(),
                loaded.grids.get(e.getKey()), 0, e.getValue())).toList();
        assertEquals(List.of(items), List.copyOf(Ae2MirrorPolicy.select(views, Map.of(), (p,k) -> true).values()));
        contents.clear();
        StorageCacheStore.loadFromFile(file, contents, slots, times, states, loaded);
        assertFalse(loaded.attach("other", contents, slots, times, states));
        assertFalse(contents.containsKey(radio));
    }

    @BeforeEach
    @AfterEach
    void reset() {
        registry.clear();
        StorageAccessConfig.get().clearMemory();
    }

    @Test
    void passiveInventoryNeverReplacesAWindowOrAConfirmedEmptyDoubleChest() {
        assertTrue(holo(a, b, 45));
        assertTrue(registry.isStorageCacheOlderThan(a, Long.MAX_VALUE));
        assertFalse(holo(a, b, 45));
        assertTrue(registry.needsStorageInspection(a));
        assertTrue(registry.needsStorageInspection(b));

        registry.cacheStorageSnapshot(b, a, Map.of(iron, 2), 53, System.currentTimeMillis());
        assertFalse(holo(a, b, 45));
        assertEquals(Map.of(iron, 2), registry.terminalStock());
        assertEquals(2, registry.getStoredCountIn(b, iron));
        assertFalse(registry.needsStorageInspection(a));
        assertFalse(registry.needsStorageInspection(b));

        registry.cacheStorageSnapshot(b, a, Map.of(), 54, System.currentTimeMillis());
        assertFalse(holo(a, b, 45));
        assertTrue(registry.terminalStock().isEmpty());
        assertEquals(54, registry.getKnownFreeSlots(a));
        assertEquals(54, registry.getKnownFreeSlots(b));
    }

    @Test
    void topologyChangeAndInvalidationClearOnlyTheAffectedPairAndKeepStations() {
        for (BlockPos3 pos : new BlockPos3[] {a, b, c}) {
            registry.registerScannedTile(WorldStation.storage(pos, "Chest"), null, a);
        }
        registry.cacheStorageSnapshot(a, b, Map.of(iron, 9), 53, 100);
        registry.cacheStorageSnapshot(c, null, Map.of(iron, 2), 26, 101);
        registry.cacheStorageSnapshot(b, c, Map.of(iron, 3), 53, 102);
        assertFalse(registry.hasCachedStorage(a));
        assertEquals(-1, registry.getKnownFreeSlots(a));
        assertEquals(Map.of(iron, 3), registry.collectAvailableStock(null));
        registry.cacheStorageSnapshot(a, null, Map.of(iron, 4), 26, 103);
        registry.markStorageReadOnlyForDeposit(c);
        registry.invalidateStorageSnapshot(c);
        assertFalse(registry.hasCachedStorage(b));
        assertFalse(registry.hasCachedStorage(c));
        assertEquals(-1, registry.getKnownFreeSlots(c));
        assertTrue(registry.isStorageCacheOlderThan(b, Long.MAX_VALUE));
        assertEquals(Map.of(iron, 4), registry.collectAvailableStock(null));
        assertEquals(3, registry.getUncachedStorageStations(null, a).size());
    }

    @Test
    void unloadedStorageLeavesBothInspectionQueuesWithoutErasingCacheOrPermissions() {
        registry.registerScannedTile(WorldStation.storage(a, "Chest"), null, a);
        registry.cacheStorageSnapshot(a, null, Map.of(iron, 7), 26, 1L);
        var world = mock(World.class);
        when(world.blockExists(a.x, a.y, a.z)).thenReturn(true);
        var empty = mock(EmptyChunk.class);
        empty.isChunkLoaded = true;
        var loaded = mock(Chunk.class);
        loaded.isChunkLoaded = true;
        when(world.getChunkFromChunkCoords(0, 0)).thenReturn(empty);
        assertTrue(registry.inspectionStations(world, a).isEmpty());
        assertTrue(registry.getUncachedStorageStations(world, a).isEmpty());
        assertEquals(7, registry.getStoredCountIn(a, iron));
        assertTrue(StorageAccessConfig.get().isStorageReadable(a, a));
        when(world.getChunkFromChunkCoords(0, 0)).thenReturn(loaded);
        assertEquals(a, registry.inspectionStations(world, a).get(0).pos);
        assertEquals(a, registry.getUncachedStorageStations(world, a).get(0).pos);
    }

    @Test
    void explicitInspectionCanReopenOldInventoryWithoutDiscardingPlanningStock() {
        registry.registerScannedTile(WorldStation.storage(a, "Chest"), null, a);
        registry.cacheStorageSnapshot(a, null, Map.of(iron, 7), 26, 1L);
        assertTrue(registry.hasCachedStorage(a));
        assertEquals(a, registry.getUncachedStorageStations(null, a).get(0).pos);
        assertEquals(7, registry.getStoredCountIn(a, iron));
        registry.cacheStorageSnapshot(a, null, Map.of(iron, 7), 26, System.currentTimeMillis());
        assertTrue(registry.getUncachedStorageStations(null, a).isEmpty());
        assertTrue(StorageObservation.stale(0, 100, 500));
        assertTrue(StorageObservation.stale(101, 100, 500));
        assertFalse(StorageObservation.stale(99, 100, 500));
    }

    @Test
    void inspectionReopensFreshStorageOncePerDoubleChestAndHonorsRemoval() {
        registry.registerScannedTile(WorldStation.storage(a, "Chest"), null, a);
        registry.registerScannedTile(WorldStation.storage(b, "Chest"), null, a);
        StorageAccessConfig access = StorageAccessConfig.get();
        access.rememberChestPartner(a, b);
        registry.cacheStorageSnapshot(a, b, Map.of(iron, 9), 53, System.currentTimeMillis());
        assertTrue(registry.getUncachedStorageStations(null, a).isEmpty());
        assertEquals(1, registry.inspectionStations(null, a).size());
        access.setRemoved(List.of(b), true, true);
        assertTrue(registry.inspectionStations(null, a).isEmpty());
        assertTrue(access.removedPositions(true).containsAll(List.of(a, b)));
        access.setRemoved(List.of(a), true, false);
        assertEquals(1, registry.inspectionStations(null, a).size());
    }

    @Test
    void inventoryRefreshNeedsEveryPlayerSlotOnceIncludingTheHotbar() {
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("container.chest", false, 27));
        assertTrue(RemoteMteGuiProbe.includesMainInventory(window));
        window.inventorySlots.remove(window.inventorySlots.size() - 1);
        window.inventorySlots.add(new net.minecraft.inventory.Slot(player, 0, 0, 0));
        assertFalse(RemoteMteGuiProbe.includesMainInventory(window));
    }

    @Test
    void anExistingSnapshotOrAnUnusableWindowDoesNotCountAsAnInspection() {
        registry.cacheStorageSnapshot(a, null, Map.of(iron, 9), 26, System.currentTimeMillis());
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("container.chest", false, 27));
        window.windowId = 8;
        assertFalse(registry.recordInspectedInventory(a, window));
        assertEquals(9, registry.getStoredCountIn(a, iron));
        ChestWindowSync.applied(window, 8, window.inventorySlots.size());
        assertTrue(registry.recordInspectedInventory(a, window));
        assertEquals(0, registry.getStoredCountIn(a, iron));
        assertEquals(27, registry.getKnownFreeSlots(a));
        var empty = new ContainerChest(player, new InventoryBasic("invalid", false, 0));
        empty.windowId = 9;
        ChestWindowSync.applied(empty, 9, empty.inventorySlots.size());
        assertFalse(registry.recordInspectedInventory(a, empty));
    }

    @Test
    void emptyNativeSyncClearsStockAndCapacityChangesCountAsUpdates() {
        assertTrue(nativeRead(12, 0));
        assertFalse(nativeRead(12, 0));
        assertTrue(nativeRead(12, 1));
        assertFalse(holo(a, null, 90));
        assertEquals(12, registry.getStoredCountIn(a, iron));
        assertTrue(nativeRead(0, 2));
        assertFalse(holo(a, null, 90));
        assertTrue(registry.terminalStock().isEmpty());
        assertEquals(2, registry.getKnownFreeSlots(a));
        assertFalse(registry.needsStorageInspection(a));
        assertFalse(new StorageObservation(Source.WINDOW, "Chest", null, false).acceptsPassive(Source.TILE));
    }

    @Test
    void diskRestoresOnlyPhysicalInventoriesAndRequiresBothHalves(@TempDir File temp) {
        File file = new File(temp, "pair.dat");
        BlockPos3 bag = new BlockPos3(1, WorldStation.VIRTUAL_BACKPACK_Y, 0);
        var items = Map.of(iron, 9);
        var slotCounts = Map.of(a, 53, b, 53, c, 9999);
        var times = Map.of(a, 100L, b, 100L);
        var records = Map.of(a, new StorageObservation(Source.WINDOW, "Chest", b, false),
                b, new StorageObservation(Source.WINDOW, "Chest", a, false));
        assertTrue(StorageCacheStore.saveToFile(file,
                Map.of(a, items, b, Map.of(), c, items, WorldStation.AE2_WIRELESS_POS, items, bag, items),
                slotCounts, times, records));
        var stock = new LinkedHashMap<BlockPos3, Map<ItemKey, Integer>>();
        var free = new LinkedHashMap<BlockPos3, Integer>();
        var loadedTimes = new LinkedHashMap<BlockPos3, Long>();
        var states = new LinkedHashMap<BlockPos3, StorageObservation>();
        assertEquals(2, StorageCacheStore.loadFromFile(file, stock, free, loadedTimes, states));
        assertEquals(Map.of(a, items, b, Map.of()), stock);
        assertEquals(Map.of(a, 53, b, 53), free);
        assertEquals(times, loadedTimes);
        assertEquals(b, states.get(a).partner());
        assertTrue(states.get(a).needsInspection(100, 101));
        assertFalse(states.get(a).acceptsPassive(Source.HOLO));
        assertTrue(states.get(a).replaced("Chest", null));
        assertTrue(states.get(a).acceptsReading(Source.HOLO, 100, 101));
        assertTrue(states.get(a).replaced("Trapped", b));
        assertFalse(states.get(a).replaced("Chest", b));
        assertTrue(StorageCacheStore.saveToFile(file, Map.of(a, items), slotCounts, times, records));
        assertEquals(0, StorageCacheStore.loadFromFile(file, new LinkedHashMap<>(), null));
    }

    @Test
    void v4NetworkRecordsAreSkippedAndSavingCannotAdvanceUnknownTime(@TempDir File temp) throws Exception {
        File file = new File(temp, "v4.dat");
        NBTTagCompound root = new NBTTagCompound();
        root.setInteger("v", 4);
        root.setLong("savedAt", 1000L);
        NBTTagList entries = new NBTTagList();
        for (BlockPos3 pos : new BlockPos3[] {a, b, c, WorldStation.AE2_WIRELESS_POS}) {
            NBTTagCompound entry = chestTag(pos, pos.equals(c) ? 9999 : 27, 0);
            if (pos.equals(b)) entry.setLong("t", Long.MAX_VALUE);
            entries.appendTag(entry);
        }
        root.setTag("chests", entries);
        try (var output = new FileOutputStream(file)) {
            CompressedStreamTools.writeCompressed(root, output);
        }
        var stock = new LinkedHashMap<BlockPos3, Map<ItemKey, Integer>>();
        var times = new LinkedHashMap<BlockPos3, Long>();
        var states = new LinkedHashMap<BlockPos3, StorageObservation>();
        assertEquals(2, StorageCacheStore.loadFromFile(file, stock, null, times, states));
        assertEquals(Map.of(a, 0L, b, 0L), times);
        assertTrue(states.get(a).needsInspection(1000, 1001));
        assertTrue(StorageCacheStore.saveToFile(file, stock, null, times, states));
        times.clear();
        assertEquals(2, StorageCacheStore.loadFromFile(file, stock, null, times));
        assertEquals(Map.of(a, 0L, b, 0L), times);
    }

    @Test
    void preV4EmptyMirrorIsReindexedWhileIndependentStockSurvives(@TempDir File temp) throws Exception {
        File file = new File(temp, "v3.dat");
        NBTTagCompound root = new NBTTagCompound();
        root.setInteger("v", 3);
        NBTTagList entries = new NBTTagList();
        entries.appendTag(chestTag(a, 53, 19));
        entries.appendTag(chestTag(b, 53, 0));
        entries.appendTag(chestTag(c, 27, 0));
        root.setTag("chests", entries);
        try (var output = new FileOutputStream(file)) {
            CompressedStreamTools.writeCompressed(root, output);
        }
        var stock = new LinkedHashMap<BlockPos3, Map<ItemKey, Integer>>();
        var free = new LinkedHashMap<BlockPos3, Integer>();
        assertEquals(2, StorageCacheStore.loadFromFile(file, stock, free));
        assertEquals(Map.of(a, Map.of(iron, 19), c, Map.of()), stock);
        assertEquals(Map.of(a, 53, c, 27), free);
        StorageCacheStore.saveToFile(file, stock, free);
        var reloaded = new LinkedHashMap<BlockPos3, Map<ItemKey, Integer>>();
        var states = new LinkedHashMap<BlockPos3, StorageObservation>();
        assertEquals(2, StorageCacheStore.loadFromFile(file, reloaded, null, null, states));
        assertEquals(stock, reloaded);
        assertEquals(Source.LEGACY, states.get(a).source());
        assertTrue(states.get(a).needsInspection(0, 1000));
        assertFalse(states.get(a).acceptsPassive(Source.HOLO));
        assertEquals(0, StorageCacheStore.load("gtnhrts-e2e-ignored", 0, reloaded, null));
        assertEquals(stock, reloaded);
    }

    @Test
    void oldContentsStayReadableIfTempFileCannotBeWritten(@TempDir File temp) {
        File file = new File(temp, "cache.dat");
        var previous = Map.of(a, Map.of(iron, 6));
        StorageCacheStore.saveToFile(file, previous, null);
        File tmp = new File(temp, "cache.dat.tmp");
        assertTrue(tmp.mkdir());
        assertFalse(StorageCacheStore.saveToFile(file, Map.of(), null, null, null));
        var reloaded = new LinkedHashMap<BlockPos3, Map<ItemKey, Integer>>();
        assertEquals(1, StorageCacheStore.loadFromFile(file, reloaded, null));
        assertEquals(previous, reloaded);
    }

    private NBTTagCompound chestTag(BlockPos3 pos, int free, int count) {
        NBTTagCompound entry = new NBTTagCompound();
        entry.setInteger("x", pos.x);
        entry.setInteger("y", pos.y);
        entry.setInteger("z", pos.z);
        entry.setInteger("f", free);
        NBTTagList items = new NBTTagList();
        if (count > 0) {
            NBTTagCompound item = new NBTTagCompound();
            item.setString("id", iron.registryId);
            item.setInteger("c", count);
            items.appendTag(item);
        }
        entry.setTag("i", items);
        return entry;
    }

    private boolean holo(BlockPos3 pos, BlockPos3 partner, int amount) {
        return registry.cacheStorageSnapshot(pos, partner, Map.of(iron, amount), partner == null ? 26 : 53,
                0, Source.HOLO, "Chest", Map.of());
    }

    private boolean nativeRead(int amount, int free) {
        return registry.cacheStorageSnapshot(a, null, amount > 0 ? Map.of(iron, amount) : Map.of(),
                free, System.currentTimeMillis(), Source.SYNCED, "Drawer", Map.of());
    }
}
