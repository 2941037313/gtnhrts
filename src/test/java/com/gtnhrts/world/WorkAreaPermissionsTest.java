package com.gtnhrts.world;

import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.world.StorageAccessConfig.Access;
import com.gtnhrts.world.StorageAccessConfig.AreaScope;
import com.gtnhrts.world.StorageAccessConfig.MachineMode;
import com.gtnhrts.world.StorageAccessConfig.MachineRule;
import com.gtnhrts.world.StorageAccessConfig.StorageFilterMode;
import com.gtnhrts.world.StorageAccessConfig.TransferMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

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
