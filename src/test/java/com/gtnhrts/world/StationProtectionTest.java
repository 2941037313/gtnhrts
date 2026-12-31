package com.gtnhrts.world;

import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.FacilityDraft;
import com.gtnhrts.production.lines.ProductionLineRecipeBridge;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;

import static java.util.Collections.emptyList;
import static java.util.Collections.singleton;
import static java.util.Collections.singletonList;
import static org.junit.jupiter.api.Assertions.*;

class StationProtectionTest {
    private final StationRegistry registry = StationRegistry.get();
    private final StorageAccessConfig access = StorageAccessConfig.get();
    private final PassiveBlacklistStore manual = PassiveBlacklistStore.get();
    private final ProductionLineStore lines = ProductionLineStore.get();
    private final BlockPos3 inside = new BlockPos3(11, 64, 8);
    private final BlockPos3 outside = new BlockPos3(10, 64, 8);
    private final PassiveBlacklistStore.Region region = new PassiveBlacklistStore.Region("测试", 14, 69, 11, 11, 64, 8);
    private final ItemKey iron = ItemKey.of("minecraft:iron_ingot");
    private final ItemKey coal = ItemKey.of("minecraft:coal");

    @BeforeEach
    @AfterEach
    void clear() {
        registry.clear();
        lines.clearAllInMemory();
        manual.clearAllInMemory();
        access.initializeWorkRange(false);
        access.clearMemory();
    }

    @Test
    void portableCraftingCannotBypassBackpackTransferRestrictions() {
        for (var grid : java.util.List.of(PortableGrid.WORN, PortableGrid.BACKPACK)) {
            int slot = grid == PortableGrid.WORN ? 0 : 19;
            var bag = grid.storage(slot);
            var table = grid.station(slot, "Backpack");
            assertTrue(access.isPublicStationPermitted(table, outside));
            access.addBlacklistBlock(bag);
            assertFalse(access.isPublicStationPermitted(table, outside));
            assertFalse(access.isStorageWritable(bag, outside));
            assertFalse(access.isStorageReadable(bag, outside));
            assertTrue(access.isPublicStationPermitted(PortableGrid.HALO.station(slot, "Halo"), outside));
        }
    }

    @Test
    void lateBlastFurnaceUsesControllerWhitelistButStillChecksItsPorts() {
        var port = inside.offset(0, 0, 1);
        String ebf = "gt.recipe.blastfurnace";
        var incomplete = WorldStation.gtMultiblock(inside, ebf, "高炉", 3, 1000, 1801, false,
                emptyList(), emptyList(), singletonList(outside), singletonList(port), emptyList());
        var furnace = WorldStation.gtMultiblock(inside, ebf, "高炉", 3, 1000, 1801, false,
                emptyList(), singletonList(port), singletonList(outside), singletonList(inside.offset(1, 0, 0)), emptyList());
        assertTrue(StationRegistry.requiresMachineCheck(null, 1000));
        assertTrue(StationRegistry.requiresMachineCheck(incomplete, 1000));
        assertFalse(StationRegistry.requiresMachineCheck(furnace, 1000));
        access.setMachineMode(StorageAccessConfig.MachineMode.WHITELIST);
        access.addWhitelistRegion(region);
        registry.registerScannedTile(furnace, null, outside);
        assertTrue(registry.getPlanningStations(null, outside).isEmpty());
        access.setMachineRule(inside, StorageAccessConfig.MachineRule.WHITELIST);
        assertEquals(singletonList(furnace), registry.getPlanningStations(null, outside));
        access.setMachineRule(port, StorageAccessConfig.MachineRule.BLACKLIST);
        assertEquals(StorageAccessConfig.Access.ATTACHMENT, access.stationAccess(furnace, outside));
        assertTrue(registry.getPlanningStations(null, outside).isEmpty());
    }

    @Test
    void loadedWhitelistedMachineCanReplaceAnOldStorageWithoutBypassingProtection() {
        access.setMachineMode(StorageAccessConfig.MachineMode.WHITELIST);
        assertFalse(access.isStationPermitted(inside, outside));
        access.setMachineRule(inside, StorageAccessConfig.MachineRule.WHITELIST);
        assertTrue(access.isStationPermitted(inside, outside));
        access.addMachineRegion(StorageAccessConfig.MachineRule.WHITELIST, "提取区", inside, inside.up());
        assertTrue(access.isStationPermitted(inside.up(), outside));
        assertFalse(access.isStationPermitted(outside, outside));
        assertEquals(WorkRange.NINE, access.workRange());
        assertTrue(access.isStationPermitted(inside, outside.offset(64, 0, 0)));
        assertFalse(access.isStationPermitted(inside, outside.offset(80, 0, 0)));
        assertFalse(access.isStationPermitted(inside.up(), outside.offset(80, 0, 0)));
        access.setWorkRange(WorkRange.THREE);
        assertFalse(access.isStationPermitted(inside, outside.offset(32, 0, 0)));
        assertFalse(access.isStationPermitted(inside.up(), outside.offset(32, 0, 0)));

        registry.registerScannedTile(WorldStation.storage(inside, "旧箱子"), null, outside);
        registry.cacheStorageSnapshot(inside, null, java.util.Map.of(iron, 16), 1, 1);
        assertTrue(registry.hasCachedStorage(inside));
        WorldStation extractor = WorldStation.gtMachine(inside, "gt.recipe.fluidextractor", "进阶流体提取机", 2, 512, -1);
        registry.registerScannedTile(extractor, null, outside);
        assertFalse(registry.hasCachedStorage(inside));
        assertEquals(singletonList(extractor), registry.getPlanningStations(null, outside));
        manual.addBlock(inside);
        assertTrue(registry.getPlanningStations(null, outside).isEmpty());
        assertEquals(singletonList(extractor), registry.getDiscoveredStationsForManagement(outside));
        manual.removeBlock(inside);
        assertEquals(singletonList(extractor), registry.getPlanningStations(null, outside));
    }

    @Test
    void discoveryListCannotReintroduceProtectedMachinesAndTogglingIsImmediate() {
        ProductionLine line = ProductionLine.passive("test", "隔离区", region, emptyList(), emptyList());
        lines.putLine(line);
        WorldStation machine = WorldStation.gtMachine(inside, "gt.recipe.mixer", "搅拌机", 2, 10, -1);
        registry.registerScannedTile(machine, null, outside);
        assertEquals(singletonList(machine), registry.getAllDiscoveredSortedByDistance(outside));
        assertNull(registry.getStationAt(inside));
        assertTrue(registry.getStations().isEmpty());
        assertEquals(0, registry.getEffectiveStationCount());
        lines.putLine(line.withEnabled(false));
        assertNull(registry.getStationAt(inside), "暂停不会让内部机器变成公用机器");
        assertNull(registry.getRecoveryStation(inside));
        assertEquals(0, registry.getEffectiveStationCount());
        registry.registerScannedTile(machine, null, outside);
        lines.putLine(line);
        assertTrue(registry.getStationsSortedByDistance(outside).isEmpty());
        assertFalse(access.isPublicStationPermitted(machine, outside));
        assertNull(registry.getRecoveryStation(inside));
        lines.removeLine(line.id);
        assertTrue(access.isPublicStationPermitted(machine, outside));
    }

    @Test
    void anAttachedHatchOrTheRealControllerCanVetoAnOtherwiseFreeStation() {
        WorldStation machine = new WorldStation(outside, StationType.GT_MULTIBLOCK, "gt.recipe.chemicalreactor",
                "反应釜", 3, 5, -1, 0, false, emptyList(), emptyList(), emptyList(), emptyList(), singletonList(inside));
        WorldStation oven = new WorldStation(outside, inside, StationType.RAILCRAFT_COKE_OVEN, "test:oven",
                "焦炉", 0, -1, -1, 0, false, emptyList(), emptyList(), emptyList(), emptyList(), emptyList());
        assertTrue(access.isPublicStationPermitted(machine, outside));
        lines.putLine(ProductionLine.passive("test", "保护", region, emptyList(), emptyList()));
        assertFalse(access.isPublicStationPermitted(machine, outside));
        assertFalse(access.isPublicStationPermitted(oven, outside));
        lines.removeLine("test");
        manual.addBlock(inside);
        assertFalse(access.isPublicStationPermitted(machine, outside));
        assertFalse(access.isPublicStationPermitted(oven, outside));
        manual.removeBlock(inside);
        access.addBlacklistRegion(region);
        assertFalse(access.isPublicStationPermitted(machine, outside));
    }

    @Test
    void inputChestIsPublicButInputTankAndBufferStayPrivate() throws ReflectiveOperationException {
        var tank = inside.up();
        var buffer = inside.up(2);
        var draft = new FacilityDraft("feed", "进料", outside, null);
        draft.region = region;
        draft.addPort(inside, true, false, "矿石");
        draft.addPort(tank, true, true, "供液");
        draft.buffers.add(buffer);
        var line = draft.build();
        lines.putLine(line);
        cacheInside(Map.of(iron, 18));
        assertTrue(access.isLinePortPermitted(line, inside));
        assertEquals(18, registry.collectAvailableStock(null).get(iron));
        assertFalse(registry.findStoragesContaining(iron).isEmpty());
        assertTrue(registry.acceptsTerminalDeposit(inside, outside, true));
        assertTrue(access.isLinePortPermitted(line, tank));
        for (var reserved : java.util.List.of(tank, buffer)) {
            assertFalse(access.isStorageReadable(reserved, outside));
            assertFalse(access.isStorageWritable(reserved, outside));
        }
        access.setTransferMode(inside, StorageAccessConfig.TransferMode.DEPOSIT_ONLY);
        assertTrue(access.isLinePortPermitted(line, inside));
        assertTrue(access.isStorageWritable(inside, outside));
        assertFalse(access.isStorageReadable(inside, outside));
        access.setTransferMode(inside, StorageAccessConfig.TransferMode.DEFAULT);
        lines.putLine(line.withEnabled(false));
        assertFalse(access.isStorageReadable(inside, outside));
        assertFalse(access.isStorageWritable(inside, outside));
    }

    @Test
    void outputFilterRoutesProductionWithoutHidingStoredItemsAndManualBanWins() throws ReflectiveOperationException {
        ProductionLine line = ProductionLine.passive("test", "出料", region,
                singletonList(ProductionLine.PortBinding.filtered(inside, ProductionLine.PortRole.OUTPUT_PORT,
                        singleton(iron.canonicalKey()), "铁")), java.util.Arrays.asList(iron, coal));
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(iron, 8);
        stock.put(coal, 23);
        cacheInside(stock);
        assertEquals(stock, registry.collectAvailableStock(null));
        int before = access.getRevision();
        lines.putLine(line);
        assertNotEquals(before, access.getRevision());
        assertFalse(access.isStationPermitted(inside, outside));
        assertTrue(access.isLinePortPermitted(line, inside));
        assertTrue(access.isPublicStationPermitted(WorldStation.productionLine(line), outside));
        assertTrue(access.isStorageReadable(inside, outside, iron));
        assertTrue(access.isStorageReadable(inside, outside, coal));
        assertTrue(access.isStorageWritable(inside, outside));
        assertEquals(stock, registry.collectAvailableStock(null));
        assertEquals(stock, registry.getStorageContentsSnapshot().get(inside));
        assertEquals(8, registry.getStoredCountIn(inside, iron));
        assertFalse(registry.findStoragesContaining(coal).isEmpty());
        assertTrue(ProductionLineRecipeBridge.findRecipesProducing(coal).isEmpty());
        assertFalse(ProductionLineRecipeBridge.findRecipesProducing(iron).isEmpty());
        before = access.getRevision();
        manual.addBlock(inside);
        assertNotEquals(before, access.getRevision());
        assertFalse(access.isLinePortPermitted(line, inside));
        assertFalse(access.isPublicStationPermitted(WorldStation.productionLine(line), outside));
        assertTrue(ProductionLineRecipeBridge.findRecipesProducing(iron).isEmpty());
        assertTrue(registry.getStations().isEmpty());
        assertTrue(registry.collectAvailableStock(null).isEmpty());
        assertTrue(registry.getStorageContentsSnapshot().isEmpty());
    }

    @Test
    void inspectionDistinguishesSyncedDrawersFromMissingOrUnreadableStorage() {
        assertFalse(registry.planStorageInspection(null, outside).hasSyncedStorage());
        var drawer = WorldStation.storage(inside, "抽屉");
        registry.registerScannedTile(drawer, null, outside);
        registry.cacheStorageSnapshot(inside, null, Map.of(iron, 8), 0, 1L,
                StorageObservation.Source.SYNCED, "drawer", Map.of());
        var stale = registry.planStorageInspection(null, outside);
        assertFalse(stale.hasSyncedStorage());
        assertEquals(singletonList(drawer), stale.targets());

        registry.cacheStorageSnapshot(inside, null, Map.of(), 0, System.currentTimeMillis(),
                StorageObservation.Source.SYNCED, "drawer", Map.of());
        var synced = registry.planStorageInspection(null, outside);
        assertTrue(synced.hasSyncedStorage(), "An empty synced drawer is still a successful inspection");
        assertTrue(synced.targets().isEmpty());

        var chest = WorldStation.storage(inside.offset(2, 0, 0), "箱子");
        registry.registerScannedTile(chest, null, outside);
        var mixed = registry.planStorageInspection(null, outside);
        assertTrue(mixed.hasSyncedStorage());
        assertEquals(singletonList(chest), mixed.targets());
        manual.addBlock(inside);
        var blocked = registry.planStorageInspection(null, outside);
        assertFalse(blocked.hasSyncedStorage());
        assertEquals(singletonList(chest), blocked.targets());
    }

    @Test
    void reducingRangeKeepsHistoryButDropsTheFourthRingFromBothInspectionQueuesAndPlanning() {
        var fourthRing = outside.offset(64, 0, 0);
        var chest = WorldStation.storage(fourthRing, "箱子");
        registry.registerScannedTile(chest, null, outside);
        assertEquals(singletonList(chest), registry.inspectionStations(null, outside));
        access.setWorkRange(WorkRange.SEVEN);
        assertEquals(singletonList(chest), registry.getDiscoveredStationsForManagement(outside));
        assertTrue(registry.inspectionStations(null, outside).isEmpty());
        assertTrue(registry.getUncachedStorageStations(null, outside).isEmpty());
        assertTrue(registry.getPlanningStations(null, outside).isEmpty());
        access.setWorkRange(WorkRange.NINE);
        assertEquals(singletonList(chest), registry.inspectionStations(null, outside));
    }

    @Test
    void claimModeOutlivesDisconnectButTheOldOwnerSnapshotDoesNot() {
        access.initializeWorkRange(true);
        assertTrue(access.updateClaims(access.workChunks(), java.util.Set.of(WorkChunks.Cell.at(inside))));
        var previous = access.workChunks();
        assertTrue(access.isStationPermitted(inside, inside));
        access.clearMemory();
        assertTrue(access.workChunks().usesClaims());
        assertEquals(0, access.workChunks().size());
        assertFalse(access.updateClaims(previous, java.util.Set.of(WorkChunks.Cell.at(inside))));
        assertFalse(access.isStationPermitted(inside, inside));
        assertFalse(access.canPutDirectly(inside));
    }

    @Test
    void teamClaimsDoNotSplitLinePortsOrUnprotectSavedLines(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        access.initializeWorkRange(true);
        var config = dir.resolve("work.properties");
        var edge = new BlockPos3(31, 64, 8);
        var far = edge.offset(1, 0, 0);
        access.rememberChestPartner(edge, far);
        var output = ProductionLine.PortBinding.generic(edge, ProductionLine.PortRole.OUTPUT_PORT);
        var line = ProductionLine.passive("shared", "测试", null, singletonList(output), singletonList(iron));
        lines.putLine(line);
        var furnace = WorldStation.gtMultiblock(inside, "gt.recipe.blastfurnace", "高炉", 3, 1000, 1801, false,
                emptyList(), singletonList(far.offset(1,0,0)), singletonList(outside), emptyList(), emptyList());
        for (boolean linked : new boolean[]{false, true, false}) {
            java.nio.file.Files.writeString(config, "serverUtilitiesClaims=false");
            access.loadFromFile(config.toFile());
            var cells = new java.util.HashSet<>(java.util.Set.of(new WorkChunks.Cell(0, 0), new WorkChunks.Cell(1, 0)));
            if (linked) cells.add(new WorkChunks.Cell(2, 0));
            assertTrue(access.updateClaims(access.workChunks(), cells));
            assertEquals(linked, access.isLinePermitted(line));
            assertEquals(linked, access.isLinePortPermitted(line, edge));
            assertEquals(linked, access.isPublicStationPermitted(furnace, null));
            assertEquals(linked, registry.getPlanningStations(null, far.offset(400,0,0)).stream()
                    .anyMatch(s -> s.machineId.equals(line.virtualStationMachineId())));
            assertSame(line, lines.getLine(line.id));
            assertEquals(linked, access.isStorageWritable(far, null));
        }
    }

    @Test
    void automaticDispatchHonorsEveryPhysicalLinePortButKeepsSavedBindingsAndProtection() {
        access.setWorkRange(WorkRange.THREE);
        var edge = new BlockPos3(31, 64, 8);
        var far = edge.offset(1, 0, 0);
        access.rememberChestPartner(edge, far);
        var input = ProductionLine.PortBinding.generic(inside, ProductionLine.PortRole.INPUT_PORT);
        var output = ProductionLine.PortBinding.generic(edge, ProductionLine.PortRole.OUTPUT_PORT);
        var controller = WorldStation.gtMachine(outside, "gt.recipe.macerator", "研磨机", 1, 301, -1);
        registry.registerScannedTile(controller, null, outside);
        for (var line : java.util.List.of(
                ProductionLine.passive("p", "被动", null, singletonList(output), singletonList(iron)),
                ProductionLine.blackBox("b", "整线", null, singletonList(input), singletonList(output), emptyList()),
                ProductionLine.singleMachineProxy("m", "单机", outside, emptyList(), singletonList(output), null))) {
            lines.putLine(line);
            var station = line.machinePos == null ? WorldStation.productionLine(line) : controller;
            assertTrue(access.isLinePermitted(line));
            assertEquals(StorageAccessConfig.Access.OUT_OF_RANGE, access.stationAccess(station, outside), line.name);
            assertTrue(registry.getPlanningStations(null, outside).stream().noneMatch(s -> s.machineId.equals(station.machineId)));
            assertFalse(access.isStorageWritable(far, outside));
            access.setWorkRange(WorkRange.FIVE);
            assertTrue(access.isPublicStationPermitted(station, outside));
            assertTrue(access.isStorageWritable(far, outside));
            assertTrue(registry.getPlanningStations(null, outside).stream().anyMatch(s -> s.machineId.equals(station.machineId)));
            access.setWorkRange(WorkRange.THREE);
            assertSame(line, lines.getLine(line.id));
            assertTrue(access.isLinePortPermitted(line, edge));
            assertTrue(access.isStorageWritable(far, null));
            assertFalse(access.isStorageWritable(far, outside));
            lines.clearAllInMemory();
        }
    }

    @Test
    void wirelessOnlyLineDoesNotUseSyntheticWorldOriginAsItsRangeAnchor() {
        var wireless = ProductionLine.passive("ae", "无线", null,
                singletonList(ProductionLine.PortBinding.ae2Output()), singletonList(iron));
        lines.putLine(wireless);
        var remote = outside.offset(-600, 0, 311);
        assertTrue(access.isPublicStationPermitted(WorldStation.productionLine(wireless), remote));
        assertTrue(registry.getPlanningStations(null, remote).stream().anyMatch(
                s -> s.machineId.equals(wireless.virtualStationMachineId())));
    }

    @Test
    void sharedMachineOutputIsPublicAndRechecksBothHalvesAndOtherBindings() {
        var a = inside.offset(0, 0, 4);
        var b = a.offset(1, 0, 0);
        var first = ProductionLine.singleMachineProxy("one", "一", inside, emptyList(),
                singletonList(ProductionLine.PortBinding.generic(a, ProductionLine.PortRole.OUTPUT_PORT)), null);
        var second = ProductionLine.singleMachineProxy("two", "二", outside, emptyList(),
                singletonList(ProductionLine.PortBinding.generic(b, ProductionLine.PortRole.OUTPUT_PORT)), null);
        lines.putLine(first);
        lines.putLine(second);
        access.rememberChestPartner(a, b);
        assertTrue(access.isLinePermitted(first));
        assertTrue(access.isLinePermitted(second));
        for (var side : java.util.List.of(a, b)) {
            assertTrue(access.isStorageReadable(side, null));
            assertTrue(access.isStorageWritable(side, null));
        }
        manual.addBlock(a);
        assertFalse(access.isLinePermitted(first));
        assertFalse(access.isLinePermitted(second));
        manual.removeBlock(a);
        lines.putLine(ProductionLine.singleMachineProxy("three", "三", inside.offset(2, 0, 0),
                singletonList(ProductionLine.PortBinding.generic(b, ProductionLine.PortRole.INPUT_PORT)), emptyList(), null));
        assertFalse(access.isLinePermitted(first));
        assertFalse(access.isLinePermitted(second));
        lines.removeLine("three");
        assertTrue(access.isLinePermitted(second));
        lines.removeLine("two");
        assertFalse(access.isLinePortPermitted(second, b));
        assertTrue(access.isLinePortPermitted(first, a));
    }

    @Test
    void proxyStopsIfSeparateChestsAreLaterMergedOrTheOtherHalfIsBlocked() {
        BlockPos3 input = new BlockPos3(7, 64, 8);
        BlockPos3 output = new BlockPos3(8, 64, 8);
        BlockPos3 extra = new BlockPos3(6, 64, 8);
        ProductionLine line = ProductionLine.singleMachineProxy("batch", "批量", inside,
                singletonList(ProductionLine.PortBinding.generic(input, ProductionLine.PortRole.INPUT_PORT)),
                singletonList(ProductionLine.PortBinding.generic(output, ProductionLine.PortRole.OUTPUT_PORT)), null);
        lines.putLine(line);
        assertTrue(access.isLinePermitted(line));
        access.rememberChestPartner(input, output);
        assertFalse(access.isLinePermitted(line));
        assertFalse(access.isLinePortPermitted(line, output));
        access.rememberChestPartner(input, extra);
        assertTrue(access.isLinePermitted(line));
        assertTrue(lines.isBlockedFromPublicMachine(input));
        assertTrue(access.isStorageReadable(extra, null));
        assertTrue(access.isStorageWritable(extra, null));
        manual.addBlock(extra);
        assertFalse(access.isStorageReadable(input, null));
        assertFalse(access.isStorageWritable(input, null));
        assertFalse(access.isLinePermitted(line));
        manual.removeBlock(extra);
        assertTrue(access.isLinePermitted(line));
    }

    @Test
    void proxyCannotOverrideANewPassiveZoneOrReuseOldPortBindings() {
        BlockPos3 input = new BlockPos3(7, 64, 8);
        BlockPos3 output = new BlockPos3(8, 64, 8);
        WorldStation machine = WorldStation.gtMachine(inside, "gt.recipe.mixer", "搅拌机", 2, 10, -1);
        ProductionLine proxy = ProductionLine.singleMachineProxy("proxy", "代理", inside,
                singletonList(ProductionLine.PortBinding.generic(input, ProductionLine.PortRole.INPUT_PORT)),
                singletonList(ProductionLine.PortBinding.generic(output, ProductionLine.PortRole.OUTPUT_PORT)), null);
        lines.putLine(proxy);
        assertTrue(access.isPublicStationPermitted(machine, outside));
        assertTrue(access.isLinePortPermitted(proxy, input));
        assertFalse(access.canOperateDirectly(machine));
        assertTrue(access.isStorageReadable(output, outside));
        assertTrue(access.isStorageWritable(output, outside));
        lines.putLine(ProductionLine.passive("test", "保护", region, emptyList(), emptyList()));
        assertFalse(access.isPublicStationPermitted(machine, outside));
        assertFalse(access.isLinePermitted(proxy));
        lines.putLine(proxy.withEnabled(false));
        assertFalse(access.isLinePortPermitted(proxy, input));
    }

    @Test
    void changingMaintenanceHatchProtectionAlsoStopsInFlightWork() {
        WorldStation machine = new WorldStation(outside, StationType.GT_MULTIBLOCK, "gt.recipe.mixer",
                "搅拌机", 3, 5, -1, 0, false, singletonList("gt:maint=11,64,8"),
                emptyList(), emptyList(), emptyList(), emptyList());
        registry.registerScannedTile(machine, null, outside);
        assertSame(machine, registry.getRecoveryStation(outside));
        manual.addBlock(inside);
        assertFalse(access.canOperateDirectly(machine));
        assertNull(registry.getRecoveryStation(outside));
        assertTrue(registry.getStations().isEmpty());
    }

    @Test
    void privateBuffersHideCachedStockAndBothHalvesEvenOutsideTheRegion() throws ReflectiveOperationException {
        cacheInside(Map.of(iron, 27));
        var draft = new FacilityDraft("buffer", "缓冲", null, null);
        draft.buffers.add(outside);
        var line = draft.build();
        lines.putLine(line);
        access.rememberChestPartner(inside, outside);
        for (var side : java.util.List.of(inside, outside)) {
            assertFalse(access.isStorageReadable(side, outside, iron));
            assertFalse(access.isStorageWritable(side, outside));
            assertFalse(access.canPutDirectly(side));
            assertTrue(registry.isAutomationBufferStorage(null, side));
            assertFalse(registry.acceptsTerminalDeposit(side, outside, true));
            assertFalse(access.isLinePortPermitted(line, side));
        }
        assertTrue(registry.collectAvailableStock(null).isEmpty());
        assertTrue(registry.findStoragesContaining(iron).isEmpty());
        assertTrue(registry.getStorageContentsSnapshot().isEmpty());
        assertTrue(access.isStorageWritable(outside.up(), outside));
        lines.putLine(line.withEnabled(false));
        assertFalse(access.isStorageReadable(inside, outside));
        lines.removeLine(line.id);
        assertTrue(access.isStorageReadable(inside, outside));
        assertTrue(access.isStorageWritable(inside, outside));
    }

    @Test
    void chestRolesFollowBothHalvesAndRespectPlayerTransferSettings() {
        var draft = new FacilityDraft("site", "单机", outside.up(), null);
        draft.addPort(inside, false, false, "出料");
        var line = draft.build();
        lines.putLine(line);
        access.rememberChestPartner(inside, outside);
        access.setTransferMode(outside, StorageAccessConfig.TransferMode.FETCH_ONLY);
        assertTrue(access.isStorageReadable(inside, outside));
        assertFalse(access.isStorageWritable(inside, outside));
        access.setTransferMode(outside, StorageAccessConfig.TransferMode.DEFAULT);
        assertTrue(access.isStorageWritable(inside, outside));
        draft.buffers.add(outside);
        var merged = draft.build();
        lines.putLine(merged);
        assertFalse(access.isLinePortPermitted(merged, inside));
        assertFalse(access.isStorageReadable(inside, outside));
        assertFalse(access.isStorageWritable(inside, outside));
        access.rememberChestPartner(inside, null);
        assertTrue(access.isLinePortPermitted(merged, inside));
        assertTrue(access.isStorageWritable(inside, outside));
        assertFalse(access.isStorageWritable(outside, outside));
    }

    @Test
    void aDoubleChestCannotBypassTheProtectedHalf() {
        access.rememberChestPartner(inside, outside);
        ProductionLine line = ProductionLine.passive("test", "保护", region, emptyList(), emptyList());
        lines.putLine(line);
        assertFalse(access.isStorageReadable(outside, outside));
        assertFalse(access.isStorageWritable(outside, outside));
        lines.putLine(ProductionLine.passive("test", "保护", region,
                singletonList(ProductionLine.PortBinding.generic(inside, ProductionLine.PortRole.OUTPUT_PORT)),
                singletonList(iron)));
        assertTrue(access.isStorageReadable(outside, outside, iron));
        assertTrue(access.isStorageReadable(outside, outside, coal));
        assertTrue(access.isStorageWritable(outside, outside));
        manual.addBlock(outside);
        assertFalse(access.isStorageReadable(inside, outside));
        access.rememberChestPartner(inside, null);
        assertTrue(access.isStorageReadable(inside, outside, iron));
    }

    private void cacheInside(Map<ItemKey, Integer> stock) throws ReflectiveOperationException {
        Field field = StationRegistry.class.getDeclaredField("storageContents");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<BlockPos3, Map<ItemKey, Integer>> cache = (Map<BlockPos3, Map<ItemKey, Integer>>) field.get(registry);
        cache.put(inside, stock);
    }

    @Test
    void returningToSupplyOriginUsesCurrentPermissionsAndRealCachedAmounts() throws ReflectiveOperationException {
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(iron, 6);
        cacheInside(stock);
        BlockPos3 remoteBench = inside.offset(access.getStorageScanRadius() + 1, 0, 0);
        assertTrue(registry.estimateStockAt(null, remoteBench).isEmpty());
        assertEquals(6, registry.estimateStockAt(null, outside).get(iron));
        stock.put(iron, 2);
        assertEquals(2, registry.estimateStockAt(null, outside).get(iron));
        assertTrue(registry.estimateStockAt(null, remoteBench).isEmpty());
        access.setTransferMode(inside, StorageAccessConfig.TransferMode.DEPOSIT_ONLY);
        assertTrue(registry.estimateStockAt(null, outside).isEmpty());
        access.setTransferMode(inside, StorageAccessConfig.TransferMode.DEFAULT);
        lines.putLine(ProductionLine.passive("test", "保护", region, emptyList(), emptyList()));
        assertTrue(registry.estimateStockAt(null, outside).isEmpty());
        lines.clearAllInMemory();
        access.addBlacklistBlock(inside);
        assertTrue(registry.estimateStockAt(null, outside).isEmpty());
    }

    @Test void hostCanUseItsOwnHatchesButCannotExposeItsProtectedNeighbors() {
        var port = inside.offset(0,0,1);
        var furnace = WorldStation.gtMultiblock(inside,"gt.recipe.blastfurnace","EBF",3,1000,1801,false,
                emptyList(),singletonList(port),singletonList(outside),emptyList(),emptyList());
        var setup = new ProductionLine.Setup(singletonList(ItemKey.fluid("oxygen")),emptyList(),-1);
        var line = new ProductionLine("owner","test",ProductionLine.Mode.SINGLE_MACHINE_PROXY,region,inside,
                emptyList(), emptyList(), emptyList(), emptyList(),true,setup);
        lines.putLine(line);
        registry.registerScannedTile(furnace,null,outside);
        assertEquals(setup, registry.getPlanningStations(null,outside).get(0).setup);
        assertTrue(access.isPublicStationPermitted(furnace, outside));
        assertTrue(access.isMachinePartPermitted(port,inside));
        assertFalse(access.isMachinePartPermitted(port,outside));
        assertFalse(access.isStationPermitted(port,outside));
        assertFalse(access.isStorageReadable(port,outside));
        access.setRemoved(singletonList(port),false,true);
        assertFalse(access.isPublicStationPermitted(furnace,outside));
    }

    @Test void wasteRequiresItsOriginalLineSpecificPermission() {
        var water = ItemKey.fluid("water");
        var acid = ItemKey.fluid("testacid");
        var waste = new ProductionLine.Waste(outside, true,java.util.List.of(acid,water));
        var setup = new ProductionLine.Setup(emptyList(),emptyList(),-1,waste);
        var line = new ProductionLine("acid","test",ProductionLine.Mode.SINGLE_MACHINE_PROXY,null,inside,
                emptyList(),emptyList(),emptyList(),emptyList(),true,setup);
        lines.putLine(line);
        assertTrue(access.permitsWaste(line,outside,"testacid"));
        assertFalse(access.permitsWaste(line,outside,"water"));
        assertFalse(access.permitsWaste(line,inside,"testacid"));
        assertFalse(access.isStorageReadable(outside,inside));
        assertFalse(access.isStorageWritable(outside,inside));
        lines.putLine(line.withEnabled(false));
        assertFalse(access.permitsWaste(line,outside,"testacid"));
        assertFalse(access.isStorageReadable(outside,inside));
    }
}
