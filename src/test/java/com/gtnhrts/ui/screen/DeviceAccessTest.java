package com.gtnhrts.ui.screen;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.Access;
import com.gtnhrts.world.StorageAccessConfig.MachineMode;
import com.gtnhrts.world.StorageAccessConfig.MachineRule;
import com.gtnhrts.world.StorageAccessConfig.StorageFilterMode;
import com.gtnhrts.world.StorageAccessConfig.TransferMode;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class DeviceAccessTest {
    private final BlockPos3 here = new BlockPos3(1,64,1);
    private final WorldStation machine = WorldStation.gtMachine(here,"gt.recipe.mixer","搅拌机",2,100,-1);
    private final WorldStation peer = WorldStation.gtMachine(here.up(),"gt.recipe.mixer","搅拌机",2,100,-1);
    private final WorldStation chest = WorldStation.storage(here.up(2), "箱子");

    @Test void filteredGroupCanGrant26DevicesInOneSaveAndSkipsStaleOrDeniedOnes(@TempDir Path dir) {
        var file = dir.resolve("batch.properties").toFile();
        var rules = StorageAccessConfig.createIsolatedForTest(file);
        rules.setMachineMode(MachineMode.WHITELIST);
        var rows = new java.util.ArrayList<DeviceCatalog.Device>();
        var stations = new java.util.HashMap<BlockPos3, WorldStation>();
        for (int i = 0; i < 30; i++) {
            var station = WorldStation.gtMachine(here.up(i), "gt.recipe.mixer", "搅拌机", 2, 100, -1);
            rows.add(new DeviceCatalog.Device(station, DeviceCatalog.Category.SINGLE, Access.NOT_LISTED, false, false,
                    null, null, DeviceCatalog.State.RESTRICTED, ""));
            stations.put(station.pos, station);
        }
        rules.setMachineRule(here.up(26), MachineRule.BLACKLIST);
        stations.remove(here.up(27));
        stations.put(here.up(28), WorldStation.gtMachine(here.up(28), "gt.recipe.mixer", "新机器", 3, 101, -1));
        rules.setRemoved(java.util.List.of(here.up(29)), false, true);
        rows.add(rows.get(0));
        int revision = rules.getRevision();
        assertEquals(26, DeviceAccess.allowSelected(rules, rows, here, stations::get));
        assertEquals(revision + 1, rules.getRevision());
        assertEquals(0, DeviceAccess.allowSelected(rules, rows, here, stations::get));
        assertEquals(revision + 1, rules.getRevision());
        var saved = StorageAccessConfig.createIsolatedForTest(file);
        assertEquals(26, saved.machineMarks(MachineRule.WHITELIST).size());
        assertEquals(MachineRule.BLACKLIST, saved.machineRule(here.up(26)));
        assertTrue(saved.isRemovedHere(here.up(29), false));
        assertEquals(MachineMode.WHITELIST, saved.getMachineMode());
        assertTrue(saved.getWhitelistPositions().isEmpty());
    }

    @Test void linkedSaveExplainsBothTabsAndGrantIsLimitedToTheSelectedAddress(@TempDir Path dir) {
        var file = dir.resolve("linked.properties").toFile();
        var rules = StorageAccessConfig.createIsolatedForTest(file);
        rules.setMachineMode(MachineMode.LINKED);
        rules.setFilterMode(StorageFilterMode.WHITELIST);
        rules.setTransferMode(chest.pos, TransferMode.FETCH_ONLY);
        int rev = rules.getRevision();
        assertEquals(DeviceAccess.LINKED, DeviceAccess.restriction(rules,false));
        assertEquals(DeviceAccess.LINKED, DeviceAccess.restriction(rules,true));
        assertEquals(rev, rules.getRevision());
        assertEquals(Access.NOT_LISTED, rules.stationAccess(machine,here));
        assertTrue(DeviceAccess.allow(rules,machine,here));
        assertEquals(Access.ALLOWED, rules.stationAccess(machine,here));
        assertEquals(Access.NOT_LISTED, rules.stationAccess(peer,here));
        assertFalse(rules.isStorageReadable(chest.pos,here));
        assertTrue(DeviceAccess.allow(rules,chest,here));
        assertTrue(rules.isStorageReadable(chest.pos,here));
        assertFalse(rules.isStorageWritable(chest.pos,here));
        assertEquals(StorageFilterMode.WHITELIST, rules.getFilterMode());
        rules.setMachineRule(peer.pos, MachineRule.BLACKLIST);
        assertFalse(DeviceAccess.allow(rules,peer,here));
        assertTrue(DeviceAccess.LINKED.restoreDefault(rules));
        var saved = StorageAccessConfig.createIsolatedForTest(file);
        assertEquals(MachineMode.LINKED,saved.getMachineMode());
        assertEquals(StorageFilterMode.BLACKLIST,saved.getFilterMode());
        assertEquals(MachineRule.WHITELIST, saved.machineRule(here));
        assertTrue(saved.isInStorageWhitelist(chest.pos));
        assertFalse(saved.isStorageWritable(chest.pos,here));
        assertEquals(Access.MACHINE_DENIED,saved.stationAccess(peer,here));
        assertFalse(DeviceAccess.LINKED.restoreDefault(saved));
    }

    @Test void independentModesAndCoveredHybridAreNeverSilentlyCleared(@TempDir Path dir) {
        var rules = StorageAccessConfig.createIsolatedForTest(dir.resolve("separate.properties").toFile());
        rules.setMachineMode(MachineMode.WHITELIST);
        rules.setFilterMode(StorageFilterMode.HYBRID);
        assertEquals(DeviceAccess.NONE,DeviceAccess.restriction(rules,true));
        rules.addWhitelistBlock(chest.pos);
        assertEquals(DeviceAccess.STORAGE, DeviceAccess.opensOnLastRemoval(rules));
        rules.addBlacklistBlock(chest.pos);
        assertTrue(rules.isWhitelistCovered());
        assertEquals(DeviceAccess.NONE, DeviceAccess.opensOnLastRemoval(rules));
        assertEquals(DeviceAccess.MACHINES,DeviceAccess.restriction(rules,false));
        assertEquals(DeviceAccess.STORAGE,DeviceAccess.restriction(rules,true));
        assertFalse(DeviceAccess.LINKED.restoreDefault(rules));
        assertTrue(DeviceAccess.MACHINES.restoreDefault(rules));
        assertEquals(Access.ALLOWED,rules.stationAccess(machine,here));
        assertFalse(rules.isStorageReadable(here,here));
        assertFalse(DeviceAccess.allow(rules,chest,here));
        assertTrue(DeviceAccess.STORAGE.restoreDefault(rules));
        assertTrue(rules.isStorageReadable(here,here));
        assertFalse(rules.isStorageReadable(chest.pos,here));
    }

    @Test void removeAndRestoreNeverTouchAnotherMachineOrGrantMissingAccess(@TempDir Path dir) {
        var rules = StorageAccessConfig.createIsolatedForTest(dir.resolve("removed.properties").toFile());
        rules.setMachineMode(MachineMode.WHITELIST);
        rules.setMachineRule(peer.pos,MachineRule.WHITELIST);
        assertTrue(DeviceAccess.toggleRemoved(rules,here,false,false));
        assertFalse(DeviceAccess.toggleRemoved(rules,here,false,false));
        assertEquals(Access.MACHINE_DENIED,rules.stationAccess(machine,here));
        assertFalse(DeviceAccess.allow(rules,machine,here));
        assertTrue(DeviceAccess.toggleRemoved(rules,here,false,true));
        assertEquals(Access.NOT_LISTED,rules.stationAccess(machine,here));
        assertEquals(Access.ALLOWED,rules.stationAccess(peer,here));
        assertFalse(DeviceAccess.allow(rules,WorldStation.waterSource(here),here));
    }
}
