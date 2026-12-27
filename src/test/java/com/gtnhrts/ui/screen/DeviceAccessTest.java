package com.gtnhrts.ui.screen;

import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.StationDiagnostics;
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
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.client.RtsI18n.zhEn;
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
        assertEquals(26, DeviceAccess.allowSelected(rules, rows, here, stations::get, Map.of()));
        assertEquals(revision + 1, rules.getRevision());
        assertEquals(0, DeviceAccess.allowSelected(rules, rows, here, stations::get, Map.of()));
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
        assertEquals(DeviceAccess.STORAGE, DeviceAccess.restriction(rules,true));
        rules.addBlacklistBlock(chest.pos);
        assertTrue(rules.isWhitelistCovered());
        assertTrue(rules.onlyListedStorage());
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
        var ready = List.of(row(machine, false));
        assertEquals(1, change(rules, ready, true, machine).changed());
        assertEquals(1, change(rules, ready, true, machine).stale());
        assertEquals(Access.MACHINE_DENIED,rules.stationAccess(machine,here));
        assertFalse(DeviceAccess.allow(rules,machine,here));
        assertEquals(new DeviceAccess.Changes(1, 0, 0, 1), change(rules, List.of(row(machine, true)), false, machine));
        assertEquals(Access.NOT_LISTED,rules.stationAccess(machine,here));
        assertEquals(Access.ALLOWED,rules.stationAccess(peer,here));
        assertFalse(DeviceAccess.allow(rules,WorldStation.waterSource(here),here));
    }

    @Test void aBatchSkipsReplacedAndBusyDevicesAndPersistsTheRestOnce(@TempDir Path dir) {
        var file = dir.resolve("machines.properties").toFile();
        var rules = StorageAccessConfig.createIsolatedForTest(file);
        var old = WorldStation.gtMachine(here.up(3),"gt.recipe.mixer","搅拌机",2,100,-1);
        var changed = WorldStation.gtMachine(old.pos,"gt.recipe.mixer","搅拌机",2,101,-1);
        var fourth = WorldStation.gtMachine(here.up(4),"gt.recipe.mixer","搅拌机",2,100,-1);
        var live = Map.of(here, machine, peer.pos, peer, changed.pos, changed, fourth.pos, fourth);
        var selected = List.of(row(machine, false), row(peer, false), row(old, false), row(fourth, false), row(machine, false));
        int revision = rules.getRevision();
        var result = DeviceAccess.changeRemoved(rules, selected, false, true, here, live::get, Map.of(), peer.pos::equals);
        assertEquals(new DeviceAccess.Changes(2, 1, 1, 0), result);
        assertEquals(revision + 1, rules.getRevision());
        var saved = StorageAccessConfig.createIsolatedForTest(file);
        assertEquals(java.util.Set.of(here, fourth.pos), saved.removedPositions(false));
        var restore = List.of(row(machine, true), row(fourth, true));
        assertEquals(2, DeviceAccess.changeRemoved(saved, restore, false, false, here, live::get, Map.of(), p -> false).changed());
        assertTrue(StorageAccessConfig.createIsolatedForTest(file).removedPositions(false).isEmpty());
    }

    private ActiveMachineRun loadedMachine() {
        var output = ItemKey.of("minecraft:iron_ingot");
        var recipe = new RecipeStep("test:mixer", RecipeStep.Kind.GT_MACHINE, machine.machineId,
                1, -1, 100, List.of(), List.of(), false, output, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, machine, 1, 1, Map.of(), List.of());
        var run = new ActiveMachineRun(stage, 0);
        run.loadedOnce = true;
        return run;
    }

    @Test void pausedLoadProtectsTheSameDeviceInTheGridAndTheWorld(@TempDir Path dir) throws Exception {
        var rules = StorageAccessConfig.createIsolatedForTest(dir.resolve("picked.properties").toFile());
        var run = loadedMachine();
        var job = new ProductionJob(ProductionPlan.ok(run.stage.recipe.primaryOutput, 1,
                List.of(run.stage), Map.of(), Map.of(), null));
        job.pauseByUser(null);
        // A transfer can be interrupted before the normal running-stage registration.
        var interrupted = ProductionJob.class.getDeclaredField("interruptedLoad");
        interrupted.setAccessible(true);
        interrupted.set(job, run);
        assertTrue(job.isPausedOrSuspended());
        assertTrue(job.getRunningRunsSnapshot().isEmpty());
        assertNull(job.getHighlightedTarget());
        var busy = DeviceAccess.occupied(rules, false, null, job.recoveryRuns());
        assertEquals(Set.of(here), busy);
        var live = Map.of(here, machine, peer.pos, peer);
        int revision = rules.getRevision();
        assertEquals(1, DeviceAccess.changeRemoved(rules, List.of(row(machine, false)), false, true,
                here, live::get, Map.of(), busy::contains).busy());
        var blocked = DeviceAccess.changePicked(rules, RegionAction.REMOVE_MACHINE, false, List.of(here), live::get, busy);
        assertFalse(blocked.ok);
        assertEquals("DEVICE_BUSY", blocked.code);
        assertTrue(blocked.message.contains(zhEn("未拉黑", "Nothing was blacklisted")));
        assertEquals(revision, rules.getRevision());
        var mixed = DeviceAccess.changePicked(rules, RegionAction.REMOVE_MACHINE, false,
                List.of(here, peer.pos), live::get, busy);
        assertTrue(mixed.ok);
        assertTrue(mixed.message.startsWith(zhEn("拉黑机器", "Blacklist machines")));
        assertTrue(mixed.message.contains("× 1"));
        assertEquals(Set.of(peer.pos), rules.removedPositions(false));
        assertEquals(revision + 1, rules.getRevision());
    }

    @Test void aPersistentAreaNeverPartiallyExcludesAnInFlightMachineOrOutputChest(@TempDir Path dir) {
        var rules = StorageAccessConfig.createIsolatedForTest(dir.resolve("working-area.properties").toFile());
        var run = loadedMachine();
        var partner = chest.pos.offset(1,0,0);
        var lineOutput = chest.pos.offset(8,0,0);
        var reserved = chest.pos.offset(12,0,0);
        var sharedBus = chest.pos.offset(-2,0,0);
        var sharedController = sharedBus.down();
        run.reservedDestinations.add(reserved);
        run.sharedFurnaceBuses.put(sharedBus, sharedController);
        run.outputBoxes.put(chest.pos, new ActiveMachineRun.OutputBox(here, partner, 0));
        run.boundLine = ProductionLine.singleMachineProxy("bound", "line", here, List.of(),
                List.of(ProductionLine.PortBinding.generic(lineOutput, ProductionLine.PortRole.OUTPUT_PORT)), null);
        var machines = DeviceAccess.occupied(rules, false, null, List.of(run));
        var storage = DeviceAccess.occupied(rules, true, null, List.of(run));
        assertEquals(Set.of(here, sharedController), machines);
        assertEquals(Set.of(chest.pos, partner, lineOutput, reserved, sharedBus), storage);
        int revision = rules.getRevision();
        var hit = DeviceAccess.changePicked(rules, RegionAction.REMOVE_MACHINE, true,
                List.of(peer.pos, here), pos -> null, machines);
        assertFalse(hit.ok);
        assertTrue(hit.message.contains(zhEn("未拉黑任何设备", "Nothing was blacklisted")));
        assertFalse(rules.isRemovedHere(peer.pos, false), "a rejected rectangle must not mark its other end");
        assertFalse(DeviceAccess.changePicked(rules, RegionAction.REMOVE_STORAGE, true,
                List.of(partner.up(), partner), pos -> null, storage).ok);
        assertFalse(DeviceAccess.changePicked(rules, RegionAction.REMOVE_STORAGE, true,
                List.of(lineOutput, lineOutput.up()), pos -> null, storage).ok);
        assertEquals(revision, rules.getRevision());
        assertTrue(rules.removedAreas(false).isEmpty());
        assertTrue(rules.removedAreas(true).isEmpty());
        // No broad ban on the other device class, adjacent devices, or restoring an exclusion.
        assertTrue(DeviceAccess.changePicked(rules, RegionAction.REMOVE_STORAGE, true,
                List.of(here, peer.pos), pos -> null, storage).ok);
        assertTrue(DeviceAccess.changePicked(rules, RegionAction.REMOVE_MACHINE, true,
                List.of(peer.pos, chest.pos), pos -> null, machines).ok);
        assertTrue(rules.isRemovedHere(peer.pos, false));
        assertTrue(StationDiagnostics.restriction(peer, rules, here).contains(zhEn("拉黑", "blacklisted")));
        assertFalse(rules.isRemovedHere(here, false));
        var cleared = DeviceAccess.changePicked(rules, RegionAction.RESTORE_MACHINE, true,
                List.of(here, chest.pos), pos -> null, machines);
        assertTrue(cleared.ok);
        assertTrue(cleared.message.startsWith(zhEn("机器解除拉黑", "Unblock machines")));
        assertFalse(rules.isRemovedHere(peer.pos, false));
    }

    @Test void aDoubleChestCountsOnceAndEitherHalfCanBlockTheChange() {
        var rules = org.mockito.Mockito.mock(StorageAccessConfig.class);
        var second = WorldStation.storage(chest.pos.offset(1,0,0), chest.displayName);
        org.mockito.Mockito.when(rules.chestPartner(chest.pos)).thenReturn(second.pos);
        org.mockito.Mockito.when(rules.chestPartner(second.pos)).thenReturn(chest.pos);
        var live = Map.of(chest.pos, chest, second.pos, second);
        var rows = live.values().stream().map(st -> new DeviceCatalog.Device(st, DeviceCatalog.Category.CHEST,
                Access.ALLOWED, true, true, rules.chestPartner(st.pos), null, DeviceCatalog.State.READY, "")).toList();
        var busy = DeviceAccess.changeRemoved(rules, rows, true, true, here, live::get, Map.of(), second.pos::equals);
        assertEquals(new DeviceAccess.Changes(0,0,1,0), busy);
        var result = DeviceAccess.changeRemoved(rules, rows, true, true, here, live::get, Map.of(), pos -> false);
        assertEquals(new DeviceAccess.Changes(1,0,0,0), result);
        org.mockito.Mockito.verify(rules).setRemoved(List.of(rows.get(0).station().pos), true, true);
    }

    @Test void aTankAtTheSameAddressCannotInheritTheSelectedChest() {
        var selection = new DeviceCatalog.Device(chest, DeviceCatalog.Category.CHEST, Access.ALLOWED,
                true, true, null, null, DeviceCatalog.State.READY, "");
        var tank = WorldStation.storage(chest.pos, "储罐");
        assertEquals(chest.machineId, tank.machineId);
        assertFalse(DeviceAccess.sameDevice(selection, tank, null, null));
        assertFalse(DeviceAccess.sameDevice(selection, chest, here, null));
        assertTrue(DeviceAccess.sameDevice(selection, chest, null, null));
    }

    @Test void removingOneMeEntranceDoesNotAffectItsPeersOrFollowANetworkChange(@TempDir Path dir) {
        var rules = StorageAccessConfig.createIsolatedForTest(dir.resolve("entrances.properties").toFile());
        var other = WorldStation.storage(here.up(3), "ME");
        var entrance = new DeviceCatalog.Device(chest, DeviceCatalog.Category.ME, Access.ALLOWED,
                true, true, null, here, DeviceCatalog.State.READY, "");
        var live = Map.of(chest.pos, chest, other.pos, other);
        var rows = List.of(entrance);
        var moved = DeviceAccess.changeRemoved(rules, rows, true, true, here, live::get,
                Map.of(chest.pos, other.pos), p -> false);
        assertEquals(1, moved.stale());
        var result = DeviceAccess.changeRemoved(rules, rows, true, true, here, live::get,
                Map.of(chest.pos, here, other.pos, here), p -> false);
        assertEquals(1, result.changed());
        assertTrue(rules.removed(chest.pos, true));
        assertFalse(rules.removed(other.pos, true));
    }

    @Test void restoringOneAddressInARemovedAreaKeepsNeighborsExcluded(@TempDir Path dir) {
        var rules = StorageAccessConfig.createIsolatedForTest(dir.resolve("region.properties").toFile());
        rules.setRemovedArea(new com.gtnhrts.world.PassiveBlacklistStore.Region("test", 0, 62, 0, 4, 66, 4), false, true);
        assertEquals(1, change(rules, List.of(row(machine, true)), false, machine).changed());
        assertFalse(rules.isRemovedHere(here, false));
        assertTrue(rules.isRemovedHere(peer.pos, false));
        assertTrue(rules.isRemovedHere(here.offset(1,0,0), false));
    }

    private static DeviceCatalog.Device row(WorldStation station, boolean removed) {
        return new DeviceCatalog.Device(station, DeviceCatalog.Category.machine(station), Access.ALLOWED,
                false, false, null, null, removed ? DeviceCatalog.State.REMOVED : DeviceCatalog.State.READY, "");
    }

    private DeviceAccess.Changes change(StorageAccessConfig rules, List<DeviceCatalog.Device> rows,
                                        boolean remove, WorldStation machine) {
        return DeviceAccess.changeRemoved(rules, rows, false, remove, here, p -> machine, Map.of(), p -> false);
    }

    @Test void changedContainerOrNetworkIsNotGrantedStorageAccess(@TempDir Path dir) {
        var rules = StorageAccessConfig.createIsolatedForTest(dir.resolve("storage-change.properties").toFile());
        assertTrue(rules.setOnlyListedStorage(true));
        var rows = List.of(new DeviceCatalog.Device(chest, DeviceCatalog.Category.CHEST, Access.NOT_LISTED,
                false, false, null, null, DeviceCatalog.State.RESTRICTED, ""));
        var replacement = WorldStation.storage(chest.pos, "储罐");
        assertEquals(0, DeviceAccess.allowSelected(rules, rows, here, p -> replacement, Map.of()));
        assertEquals(0, DeviceAccess.allowSelected(rules, rows, here, p -> chest, Map.of(chest.pos, here)));
        assertEquals(Access.NOT_LISTED, rules.stationAccess(chest, here));
        assertEquals(1, DeviceAccess.allowSelected(rules, rows, here, p -> chest, Map.of()));
        assertEquals(Access.ALLOWED, rules.stationAccess(chest, here));
    }

    @Test void emptySelectionDoesNotReleaseOtherStorageOrAffectMachines(@TempDir Path dir) {
        var file = dir.resolve("storage-only.properties").toFile();
        var rules = StorageAccessConfig.createIsolatedForTest(file);
        rules.setMachineMode(MachineMode.LINKED);
        assertTrue(rules.setOnlyListedStorage(true));
        assertEquals(DeviceAccess.STORAGE, DeviceAccess.restriction(rules, true));
        assertEquals(DeviceAccess.NONE, DeviceAccess.restriction(rules, false));
        assertEquals(Access.NOT_LISTED, rules.stationAccess(chest, here));
        assertTrue(DeviceAccess.allow(rules, chest, here));
        assertTrue(rules.isStorageReadable(chest.pos, here));
        assertTrue(rules.setStorageListed(chest.pos, false));
        var after = StorageAccessConfig.createIsolatedForTest(file);
        assertEquals(Access.NOT_LISTED, after.stationAccess(chest, here));
        assertEquals(Access.ALLOWED, after.stationAccess(machine, here));
        assertFalse(DeviceAccess.LINKED.restoreDefault(after));
        assertTrue(DeviceAccess.STORAGE.restoreDefault(after));
        assertTrue(after.isStorageReadable(chest.pos, here));
    }
}
