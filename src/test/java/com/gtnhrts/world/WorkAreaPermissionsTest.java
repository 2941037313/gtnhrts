package com.gtnhrts.world;

import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.world.StorageAccessConfig.Access;
import com.gtnhrts.world.StorageAccessConfig.AreaScope;
import com.gtnhrts.world.StorageAccessConfig.MachineMode;
import com.gtnhrts.world.StorageAccessConfig.MachineRule;
import com.gtnhrts.world.StorageAccessConfig.StorageFilterMode;
import com.gtnhrts.world.StorageAccessConfig.TransferMode;
import com.gtnhrts.world.StorageAccessConfig.MarkList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static com.gtnhrts.world.StorageMarks.Presence.*;

import static org.junit.jupiter.api.Assertions.*;

class WorkAreaPermissionsTest {
    private final BlockPos3 a = new BlockPos3(0, 64, 0);
    private final BlockPos3 b = a.offset(1, 0, 0);
    private final BlockPos3 c = a.offset(2, 0, 0);
    private final StationRegistry registry = StationRegistry.get();
    private final StorageAccessConfig access = StorageAccessConfig.get();

    @BeforeEach
    @AfterEach
    void reset() {
        registry.clear();
        access.clearMemory();
        PassiveBlacklistStore.get().clearAllInMemory();
        ProductionLineStore.get().clearAllInMemory();
    }

    @Test
    void linkedWirelessDepositDoesNotRequireAnInventoryMirrorAndHonorsRestrictions() {
        var wct = WorldStation.AE2_WIRELESS_POS;
        access.setFilterMode(StorageFilterMode.WHITELIST);
        access.setAllowAe2WirelessInWhitelistMode(true);
        assertTrue(registry.getStorageContentsSnapshot().isEmpty());
        assertTrue(registry.acceptsTerminalDeposit(wct, a, true));
        assertFalse(registry.acceptsTerminalDeposit(wct, a, false));
        assertFalse(registry.acceptsTerminalDeposit(new BlockPos3(1, WorldStation.VIRTUAL_BACKPACK_Y, 0), a, true));
        access.setAllowAe2WirelessInWhitelistMode(false);
        assertFalse(registry.acceptsTerminalDeposit(wct, a, true));
        access.setAllowAe2WirelessInWhitelistMode(true);
        registry.markStorageReadOnlyForDeposit(wct);
        assertFalse(registry.acceptsTerminalDeposit(wct, a, true));
    }

    @Test
    void rejectedDoubleChestCannotBeRetriedAtTheOtherHalfUntilSeparated() {
        access.rememberChestPartner(a, b);
        assertTrue(registry.acceptsTerminalDeposit(b, a, true));
        registry.markStorageReadOnlyForDeposit(a);
        for (var part : List.of(a, b)) {
            assertFalse(registry.acceptsTerminalDeposit(part, a, true));
            assertEquals(0, registry.getKnownFreeSlots(part));
            assertTrue(access.isStorageReadable(part, a));
        }
        assertTrue(registry.acceptsTerminalDeposit(c, a, true));
        access.rememberChestPartner(b, null);
        assertFalse(registry.acceptsTerminalDeposit(a, a, true));
        assertTrue(registry.acceptsTerminalDeposit(b, a, true));
        assertEquals(-1, registry.getKnownFreeSlots(b));
        access.rememberChestPartner(b, c);
        assertTrue(registry.acceptsTerminalDeposit(c, a, true));
        assertTrue(registry.acceptsTerminalDeposit(b, a, true));
    }

    @Test
    void scanningCraftingTerminalKeepsOneStockEndpointAndOneGrid() {
        access.setMachineMode(MachineMode.BLACKLIST);
        access.setFilterMode(StorageFilterMode.BLACKLIST);
        var terminal = WorldStation.aeTerminal(b, "AE2", true);
        registry.registerScannedTile(terminal, null, a);
        registry.registerScannedTile(terminal, null, a);
        assertSame(terminal, registry.getStationAt(b));
        assertEquals(List.of(terminal), registry.getStationsOfType(StationType.STORAGE));
        var grids = registry.getStationsOfType(StationType.CRAFTING_STATION);
        assertEquals(1, grids.size());
        assertTrue(grids.get(0).isAeCraftingStation());
        access.setMachineRule(b, MachineRule.BLACKLIST);
        assertTrue(registry.getStationsOfType(StationType.CRAFTING_STATION).isEmpty());
        assertSame(terminal, registry.getStationAt(b));
    }

    @Test
    void terminalCraftingViewRespectsStorageAndMachineAccess(@TempDir Path dir) {
        var rules = StorageAccessConfig.createIsolatedForTest(dir.resolve("ae.properties").toFile());
        rules.setMachineMode(MachineMode.BLACKLIST);
        rules.setFilterMode(StorageFilterMode.BLACKLIST);
        var wired = WorldStation.aeTerminal(b, "AE2", true);
        assertEquals(StationType.STORAGE, wired.type);
        assertNull(WorldStation.aeTerminal(a, "ME", false).craftingView());
        assertNull(WorldStation.storage(a, "Chest").craftingView());
        var grid = wired.craftingView();
        assertEquals(StationType.CRAFTING_STATION, grid.type);
        assertTrue(rules.isPublicStationPermitted(grid, a));
        rules.setMachineRule(b, MachineRule.BLACKLIST);
        assertFalse(rules.isPublicStationPermitted(grid, a));
        assertTrue(rules.isPublicStationPermitted(wired, a));
        rules.setMachineRule(b, MachineRule.DEFAULT);
        rules.setTransferMode(b, TransferMode.FETCH_ONLY);
        assertTrue(rules.isPublicStationPermitted(grid, a));
        assertFalse(rules.isStorageWritable(b, a));
        rules.setTransferMode(b, TransferMode.DEPOSIT_ONLY);
        assertFalse(rules.isPublicStationPermitted(grid, a));
        rules.setTransferMode(b, TransferMode.DISABLED);
        assertFalse(rules.isPublicStationPermitted(grid, a));
        var portable = WorldStation.aeTerminal(WorldStation.AE2_WIRELESS_POS, "WCT", true).craftingView();
        rules.setFilterMode(StorageFilterMode.WHITELIST);
        rules.setAllowAe2WirelessInWhitelistMode(false);
        assertFalse(rules.isPublicStationPermitted(portable, a));
        rules.setAllowAe2WirelessInWhitelistMode(true);
        assertTrue(rules.isPublicStationPermitted(portable, a));
    }

    @Test
    void areaWhitelistAddsDiscoveredDevicesOnceAndKeepsProtection(@TempDir Path dir) {
        var path = dir.resolve("areas.properties").toFile();
        var rules = StorageAccessConfig.createIsolatedForTest(path);
        rules.setMachineMode(MachineMode.WHITELIST);
        rules.setFilterMode(StorageFilterMode.WHITELIST);
        rules.addWorkArea("车间", AreaScope.BOTH, a, c);
        var area = rules.getWorkAreas().get(0);
        rules.setTransferMode(b, TransferMode.FETCH_ONLY);
        rules.setMachineRule(c, MachineRule.BLACKLIST);
        var mixer = WorldStation.gtMachine(a, "gt.recipe.mixer", "Mixer", 2, 10, -1);
        var rows = List.of(mixer, mixer, WorldStation.storage(b, "Chest"), WorldStation.waterSource(c),
                WorldStation.storage(c.up(), "Outside"));
        assertEquals(2, rules.whitelistArea(area, rows, false));
        assertFalse(rules.isStationPermitted(a, a));
        int revision = rules.getRevision();
        assertEquals(2, rules.whitelistArea(area, rows, true));
        assertEquals(revision + 1, rules.getRevision());
        assertEquals(0, rules.whitelistArea(area, rows, true));
        rules = StorageAccessConfig.createIsolatedForTest(path);
        rules.loadFromFile(path);
        assertTrue(rules.isStationPermitted(a, a));
        assertTrue(rules.isStorageReadable(b, a));
        assertFalse(rules.isStorageWritable(b, a));
        assertFalse(rules.isInStorageWhitelist(c.up()));
        assertEquals(MachineRule.BLACKLIST, rules.machineRule(c));
    }

    @Test
    void enabledAreasFormIndependentUnionsAndStaleEditsAreRejected(@TempDir Path dir) {
        var access = StorageAccessConfig.createIsolatedForTest(dir.resolve("areas.properties").toFile());
        access.setFilterMode(StorageFilterMode.BLACKLIST);
        assertTrue(access.addWorkArea("车间", AreaScope.MACHINES, a.up(), a));
        assertFalse(access.addWorkArea("重复", AreaScope.MACHINES, a, a.up()));
        assertTrue(access.isStationPermitted(a.up(), b));
        assertFalse(access.isStationPermitted(a.down(), a));
        assertTrue(access.isStorageReadable(b, a));
        assertTrue(access.addWorkArea("仓库", AreaScope.STORAGE, b, b));
        assertTrue(access.addWorkArea("共用", AreaScope.BOTH, c, c));
        assertFalse(access.isStorageReadable(a, a));
        assertTrue(access.isStorageReadable(b, a));
        assertFalse(access.isStationPermitted(b, a));
        assertTrue(access.isStationPermitted(c, a));
        assertTrue(access.isStorageWritable(c, a));

        var shared = access.getWorkAreas().get(2);
        assertTrue(access.updateWorkArea(shared, AreaScope.BOTH, false));
        assertFalse(access.removeWorkArea(shared));
        assertFalse(access.isStationPermitted(c, a));
        assertFalse(access.isStorageWritable(c, a));
        assertTrue(access.removeWorkArea(access.getWorkAreas().get(0)));
        assertTrue(access.isStationPermitted(c, a));
        assertFalse(access.isStorageReadable(c, a));
    }

    @Test
    void machineBoxesReplaceUnnamedPointsAndKeepSeparateNamesAcrossReload(@TempDir Path dir) {
        var file = dir.resolve("lists.properties").toFile();
        var rules = StorageAccessConfig.createIsolatedForTest(file);
        rules.setMachineMode(MachineMode.WHITELIST);
        rules.setMachineRule(a, MachineRule.WHITELIST);
        rules.setMachineRule(b, MachineRule.WHITELIST);
        rules.addBlacklistBlock(a);
        assertTrue(rules.renameMark(MarkList.MACHINE_ALLOW, a, null, "一号搅拌机"));
        assertTrue(rules.renameMark(MarkList.STORAGE_DENY, a, null, "禁取"));
        rules.addMachineRegion(MachineRule.WHITELIST, "整排", c.up(), a);
        assertEquals(java.util.Set.of(a), rules.machineMarks(MachineRule.WHITELIST));
        assertTrue(rules.isStationPermitted(c.up(), a));
        assertFalse(rules.isStationPermitted(c.up().up(), a));
        rules.addMachineRegion(MachineRule.BLACKLIST, "维修", b, b.up());
        assertFalse(rules.isMachinePartPermitted(b));
        var box = rules.machineRegions(MachineRule.BLACKLIST).get(0);
        assertTrue(rules.renameMark(MarkList.MACHINE_DENY, null, box, "检修区"));
        assertFalse(rules.removeMark(MarkList.MACHINE_DENY, null, box));

        var saved = StorageAccessConfig.createIsolatedForTest(file);
        saved.loadFromFile(file);
        assertEquals("检修区", saved.machineRegions(MachineRule.BLACKLIST).get(0).label);
        assertEquals("禁取", saved.blockLabel(MarkList.STORAGE_DENY, a));
        assertEquals("一号搅拌机", saved.blockLabel(MarkList.MACHINE_ALLOW, a));
        assertEquals(2, saved.machineRegions(MachineRule.WHITELIST).size());
        assertTrue(saved.removeMark(MarkList.MACHINE_ALLOW, a, null));
        assertTrue(saved.isStationPermitted(a, a));
        assertFalse(saved.isStorageReadable(a, a));
        saved.setMachineRule(b, MachineRule.WHITELIST);
        assertTrue(saved.isStationPermitted(b, a));
        assertFalse(saved.isStationPermitted(b.up(), a));
        assertEquals("检修区", saved.machineRegions(MachineRule.BLACKLIST).get(0).label);
        saved.clearMachineMarks(MachineRule.WHITELIST);
        assertFalse(saved.hasMachineWhitelist());
        assertFalse(saved.isMachinePartPermitted(b.up()));
    }

    @Test
    void demolitionRemovesOnlyExplicitAllowEntriesInOneSave(@TempDir Path dir) {
        var path = dir.resolve("demolition.properties").toFile();
        var rules = StorageAccessConfig.createIsolatedForTest(path);
        assertFalse(rules.hasWhitelistBlocks());
        rules.setMachineRule(a, MachineRule.WHITELIST);
        assertTrue(rules.hasWhitelistBlocks());
        rules.renameMark(MarkList.MACHINE_ALLOW, a, null, "旧机器");
        rules.addMachineRegion(MachineRule.WHITELIST, "车间", a, b);
        rules.addWhitelistBlock(a);
        rules.renameMark(MarkList.STORAGE_ALLOW, a, null, "旧箱子");
        rules.addWhitelistRegion(new PassiveBlacklistStore.Region("仓库", 0, 64, 0, 1, 64, 0));
        rules.addWhitelistBlock(c);
        rules.setMachineRule(c, MachineRule.BLACKLIST);
        rules.setTransferMode(c, TransferMode.FETCH_ONLY);
        int before = rules.getRevision();
        rules.reconcileWhitelist(pos -> PRESENT);
        assertTrue(rules.reconcileWhitelist(pos -> EMPTY).isEmpty());
        assertTrue(rules.reconcileWhitelist(pos -> EMPTY).isEmpty());
        assertEquals(Set.of(a, c), rules.reconcileWhitelist(pos -> EMPTY));
        assertFalse(rules.hasWhitelistBlocks(), "Regions alone require no demolition probes");
        assertEquals(before + 1, rules.getRevision());
        rules.loadFromFile(path);
        assertTrue(rules.getWhitelistPositions().isEmpty());
        assertTrue(rules.machineMarks(MachineRule.WHITELIST).isEmpty());
        assertEquals("", rules.blockLabel(MarkList.MACHINE_ALLOW, a));
        assertEquals("", rules.blockLabel(MarkList.STORAGE_ALLOW, a));
        assertEquals("车间", rules.machineRegions(MachineRule.WHITELIST).get(0).label);
        assertEquals("仓库", rules.getWhitelistRegions().get(0).label);
        assertEquals(MachineRule.WHITELIST, rules.machineRule(a));
        assertTrue(rules.isInStorageWhitelist(a));
        assertEquals(MachineRule.BLACKLIST, rules.machineRule(c));
        assertEquals(TransferMode.FETCH_ONLY, rules.transferMode(c));
    }

    @Test
    void emptyReservationsUnloadAndClientRollbackDoNotCountAsDemolition() {
        access.addWhitelistBlock(a);
        access.setMachineRule(b, MachineRule.WHITELIST);
        access.addBlacklistBlock(b);
        access.addWhitelistBlock(WorldStation.AE2_WIRELESS_POS);
        int before = access.getRevision();
        access.reconcileWhitelist(pos -> pos.equals(a) ? EMPTY : PRESENT);
        access.reconcileWhitelist(pos -> EMPTY);
        access.reconcileWhitelist(pos -> PRESENT);
        access.reconcileWhitelist(pos -> EMPTY);
        access.reconcileWhitelist(pos -> UNLOADED);
        for (int i = 0; i < 4; i++) assertTrue(access.reconcileWhitelist(pos -> EMPTY).isEmpty());
        assertEquals(before, access.getRevision());
        assertTrue(access.isInStorageWhitelist(a));
        assertEquals(MachineRule.WHITELIST, access.machineRule(b));
        access.reconcileWhitelist(pos -> PRESENT);
        for (int i = 0; i < 3; i++) access.reconcileWhitelist(pos -> EMPTY);
        assertTrue(access.isInStorageBlacklist(b));
        assertEquals(Set.of(WorldStation.AE2_WIRELESS_POS), access.getWhitelistPositions());
    }

    @Test
    void demolitionOfLastChestDoesNotOpenOtherStorageInHybridMode() {
        access.setFilterMode(StorageFilterMode.HYBRID);
        access.setHybridIncludeInRange(false);
        access.addWhitelistBlock(a);
        access.reconcileWhitelist(pos -> PRESENT);
        for (int i = 0; i < 3; i++) access.reconcileWhitelist(pos -> EMPTY);
        assertFalse(access.hasAnyWhitelistEntries());
        assertTrue(access.isWhitelistCovered());
        assertFalse(access.isStorageReadable(b, a));
        access.clearWhitelist();
        assertTrue(access.isStorageReadable(b, a));
    }

    @Test
    void machineModesDoNotChangeStorageAndCannotOverrideProtection() {
        WorldStation mixer = WorldStation.gtMachine(a, "gt.recipe.mixer", "搅拌机", 2, 10, -1);
        access.addBlacklistBlock(a);
        assertFalse(access.isStationPermitted(a, a));
        access.setMachineMode(MachineMode.BLACKLIST);
        assertTrue(access.isStationPermitted(a, a));
        assertFalse(access.isStorageReadable(a, a));
        access.setMachineRule(b, MachineRule.BLACKLIST);
        assertFalse(access.isStationPermitted(b, a));
        assertTrue(access.isStorageReadable(b, a));
        access.setMachineMode(MachineMode.WHITELIST);
        assertEquals(Access.NOT_LISTED, access.stationAccess(mixer, a));
        access.setMachineRule(a, MachineRule.WHITELIST);
        assertEquals(Access.ALLOWED, access.stationAccess(mixer, a));
        PassiveBlacklistStore.get().addBlock(a);
        assertEquals(Access.PROTECTED, access.stationAccess(mixer, a));
        assertFalse(access.canOperateDirectly(mixer));
        PassiveBlacklistStore.get().removeBlock(a);
        access.addWorkArea("另一车间", AreaScope.MACHINES, c, c);
        assertEquals(Access.OUTSIDE_AREA, access.stationAccess(mixer, null));
        assertFalse(access.canOperateDirectly(mixer));
    }

    @Test
    void bothHalvesOfAChestMustBeInsideStorageAreasAndRespectTransferMode(@TempDir Path dir) {
        var access = StorageAccessConfig.createIsolatedForTest(dir.resolve("storage.properties").toFile());
        access.setFilterMode(StorageFilterMode.BLACKLIST);
        access.rememberChestPartner(a, b);
        access.addWorkArea("左箱", AreaScope.STORAGE, a, a);
        for (BlockPos3 half : List.of(a, b)) {
            assertFalse(access.isStorageReadable(half, a));
            assertFalse(access.isStorageWritable(half, null));
        }
        access.addWorkArea("右箱", AreaScope.STORAGE, b, b);
        assertTrue(access.isStorageReadable(a, a));
        assertTrue(access.isStorageWritable(b, a));
        access.setTransferMode(a, TransferMode.FETCH_ONLY);
        assertTrue(access.isStorageReadable(b, a));
        assertFalse(access.isStorageWritable(b, null));
        access.setTransferMode(b, TransferMode.DEPOSIT_ONLY);
        assertFalse(access.isStorageReadable(a, null));
        assertTrue(access.isStorageWritable(a, a));
        access.setFilterMode(StorageFilterMode.WHITELIST);
        access.setAllowAe2WirelessInWhitelistMode(true);
        assertTrue(access.isStorageReadable(WorldStation.AE2_WIRELESS_POS, a));
        access.setAllowAe2WirelessInWhitelistMode(false);
        assertFalse(access.isStorageReadable(WorldStation.AE2_WIRELESS_POS, a));
    }

    @Test
    void separatingLegacyListsKeepsBothSetsAndCanBeReversed(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("shared.properties");
        Files.writeString(file, "mode=WHITELIST\nwhitelistBlocks=0,64,0\n");
        var cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        cfg.addMachineRegion(MachineRule.WHITELIST, "高炉", b, c);
        assertTrue(cfg.isStationPermitted(a, a));
        cfg.useIndependentMachineWhitelist();
        cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertEquals(MachineMode.WHITELIST, cfg.getMachineMode());
        assertTrue(cfg.isStorageReadable(a, a));
        assertFalse(cfg.isStationPermitted(a, a));
        assertTrue(cfg.isStationPermitted(b, a));
        assertFalse(cfg.isStorageReadable(b, a));
        assertEquals("高炉", cfg.machineRegions(MachineRule.WHITELIST).get(0).label);
        cfg.setMachineMode(MachineMode.LINKED);
        assertTrue(cfg.isStationPermitted(a, a));
    }

    @Test
    void oldFilesKeepSharedRulesAndNewSettingsSurviveReload(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("access.properties");
        Files.writeString(file, "mode=WHITELIST\nwhitelistBlocks=0,64,0\nblacklistBlocks=1,64,0\nnoDeposit=0,64,0\n");
        var cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertEquals(MachineMode.LINKED, cfg.getMachineMode());
        assertTrue(cfg.getWorkAreas().isEmpty());
        assertTrue(cfg.isStationPermitted(a, a));
        assertFalse(cfg.isStationPermitted(c, a));
        cfg.setMachineMode(MachineMode.WHITELIST);
        cfg.setMachineRule(b, MachineRule.WHITELIST);
        cfg.setMachineRule(c, MachineRule.BLACKLIST);
        cfg.addWorkArea("一号仓储", AreaScope.STORAGE, a, a);
        cfg.addWorkArea("预留", AreaScope.MACHINES, c, c);
        cfg.updateWorkArea(cfg.getWorkAreas().get(1), AreaScope.BOTH, false);
        var restored = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertEquals(MachineMode.WHITELIST, restored.getMachineMode());
        assertEquals(MachineRule.WHITELIST, restored.machineRule(b));
        assertEquals(MachineRule.BLACKLIST, restored.machineRule(c));
        assertEquals("一号仓储", restored.getWorkAreas().get(0).region().label);
        assertEquals(AreaScope.STORAGE, restored.getWorkAreas().get(0).scope());
        assertEquals(AreaScope.BOTH, restored.getWorkAreas().get(1).scope());
        assertFalse(restored.getWorkAreas().get(1).enabled());
        assertTrue(restored.isStationPermitted(b, a));
        assertTrue(restored.isInStorageBlacklist(b));
        assertTrue(restored.isStorageReadable(a, a));
        assertFalse(restored.isStorageWritable(a, a));
    }

    @Test
    void editingAreasInvalidatesPlannedMachinesAndTheirHatchesWithoutRescan() {
        WorldStation controller = new WorldStation(a, StationType.GT_MULTIBLOCK, "gt.recipe.chemicalreactor",
                "反应釜", 3, 5, -1, 0, false, List.of(), List.of(), List.of(), List.of(), List.of(b));
        access.setMachineMode(MachineMode.WHITELIST);
        access.setMachineRule(a, MachineRule.WHITELIST);
        registry.registerScannedTile(controller, null, a);
        WorldStation planned = registry.getPlanningStations(null, a).get(0);
        assertTrue(access.canOperateDirectly(planned));
        int revision = access.getRevision();
        access.addWorkArea("未包含输出仓", AreaScope.MACHINES, a, a);
        assertNotEquals(revision, access.getRevision());
        assertEquals(Access.ATTACHMENT, access.stationAccess(planned, null));
        assertFalse(access.canOperateDirectly(planned));
        assertNull(registry.getRecoveryStation(a));
        assertTrue(registry.getPlanningStations(null, a).isEmpty());
        assertEquals(List.of(controller), registry.getDiscoveredStationsForManagement(a));
        access.addWorkArea("补上输出仓", AreaScope.MACHINES, b, b);
        assertSame(controller, registry.getRecoveryStation(a));
    }

    @Test
    void shorelineNeverCrowdsOutAWorkbenchAndStillProvidesWaterForCrafting() {
        access.setMachineMode(MachineMode.BLACKLIST);
        access.setFilterMode(StorageFilterMode.BLACKLIST);
        var bench = WorldStation.craftingStation(a.offset(8, 0, 0), "工作台");
        var reservoir = new WorldStation(a.offset(10,0,0), StationType.WATER_SOURCE,
                "gtnhrts:water_source", "蓄水仓", 0,-1,-1);
        var tank = WorldStation.storage(a.offset(12,0,0), "储罐").withExtraTag("gtnhrts:water_source");
        for (int dx = -6; dx <= 6; dx++) for (int dz = -6; dz <= 6; dz++)
            registry.registerScannedTile(WorldStation.waterSource(a.offset(dx, -1, dz)), null, a);
        for (var device : List.of(bench, reservoir, tank)) registry.registerScannedTile(device, null, a);
        assertEquals(List.of(bench, reservoir, tank), registry.getWorkspaceDevices(a));
        assertEquals(List.of(bench, reservoir, tank), registry.getWorkspaceDevices(a.up()));
        assertEquals(3, registry.getEffectiveDeviceCount());
        assertEquals(3 + 13 * 13, registry.getEffectiveStationCount());
        assertTrue(registry.getPlanningStations(null, a).stream().anyMatch(st -> st.naturalWater));
        assertTrue(registry.getPlanningStations(null, a).contains(bench));
        assertFalse(reservoir.naturalWater);
        assertTrue(WorldStation.waterSource(b).withCleanroom(true).naturalWater);
    }

    @Test
    void managementIncludesBlockedPhysicalStationsWithoutExposingThemToPlanning() {
        access.setMachineMode(MachineMode.BLACKLIST);
        access.setMachineRule(c, MachineRule.BLACKLIST);
        WorldStation water = WorldStation.waterSource(b);
        WorldStation mixer = WorldStation.gtMachine(c, "gt.recipe.mixer", "搅拌机", 2, 10, -1);
        WorldStation chest = WorldStation.storage(a.offset(access.getStorageScanRadius() + 1, 0, 0), "箱子");
        registry.registerScannedTile(chest, null, a);
        registry.registerScannedTile(mixer, null, a);
        registry.registerScannedTile(water, null, a);
        registry.registerScannedTile(WorldStation.storage(WorldStation.AE2_WIRELESS_POS, "AE2"), null, a);
        registry.registerScannedTile(WorldStation.storage(new BlockPos3(1, WorldStation.VIRTUAL_BACKPACK_Y, 0), "背包"), null, a);
        var visible = registry.getDiscoveredStationsForManagement(a);
        assertEquals(List.of(water, mixer, chest), visible);
        assertThrows(UnsupportedOperationException.class, visible::clear);
        var planned = registry.getPlanningStations(null, a);
        assertTrue(planned.contains(water));
        assertFalse(planned.contains(mixer));
        assertFalse(planned.contains(chest));
        access.setMachineRule(c, MachineRule.DEFAULT);
        assertTrue(registry.getPlanningStations(null, a).contains(mixer));
        registry.clear();
        assertTrue(registry.getDiscoveredStationsForManagement(a).isEmpty());
        assertEquals(3, visible.size());
    }
}
