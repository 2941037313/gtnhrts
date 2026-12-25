package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.StorageUiApi;
import com.gtnhrts.ui.screen.Builder3DHud.HudLogic;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StorageAccessConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StorageListEditingTest {
    private final StorageUiApi storage = StorageUiApi.get();
    private final BlockPos3 target = new BlockPos3(-7, 64, 17);
    private final BlockPos3 next = target.offset(1, 0, 0);

    @BeforeEach
    @AfterEach
    void reset() {
        StorageAccessConfig.get().clearMemory();
        PassiveBlacklistStore.get().clearAllInMemory();
    }

    private List<StorageListRow> rows() {
        return StorageListRow.from(storage.getConfig(), storage.getPassiveBlockedRegions());
    }

    @Test
    void builderActionsMatchWorkspaceAndDoNotOfferExtraRules() {
        assertArrayEquals(new RegionAction[]{RegionAction.RESTORE_MACHINE, RegionAction.REMOVE_MACHINE,
                RegionAction.RESTORE_STORAGE, RegionAction.REMOVE_STORAGE, RegionAction.PROTECT, RegionAction.LINE},
                RegionAction.values());
        for (boolean storage : List.of(false, true)) {
            for (boolean remove : List.of(false, true)) {
                var action = RegionAction.devices(storage, remove);
                assertEquals(!storage, action.machines());
                assertEquals(remove, action.removing());
                assertEquals(remove ? "remove" : "restore", action.preview);
                assertTrue(HudLogic.isAreaBoxMode("REGION", "", false, "SINGLE", action.preview, true));
                assertFalse(HudLogic.isAreaBoxMode("REGION", "", false, "SINGLE", action.preview, false));
            }
        }
        assertEquals("passive", RegionAction.PROTECT.preview);
        assertEquals("line", RegionAction.LINE.preview);
    }

    @Test
    void savedDefaultNamesAreTranslatedForDisplayButCustomNamesAndWorldDataAreKept() {
        var generated = new PassiveBlacklistStore.Region("仓储黑名单区", 10, 1, 20, 20, 6, 40);
        var mark = new StorageListRow(StorageListRow.Kind.BLACKLIST, null, generated);
        assertEquals(mark.kind().title(), mark.label());
        assertEquals(mark.label(), mark.customName(StorageAccessConfig.get()));
        assertEquals("仓储黑名单区", generated.label);
        var oldArea = new PassiveBlacklistStore.Region("Full Area", 10, 1, 20, 20, 6, 40);
        assertTrue(StorageListRow.areaName(oldArea, 1).endsWith(" 2"));
        assertEquals("Full Area", oldArea.label);
        var named = new PassiveBlacklistStore.Region("采矿站 A", 10, 1, 20, 20, 6, 40);
        assertEquals("采矿站 A", StorageListRow.areaName(named, 0));
        assertEquals("采矿站 A", new StorageListRow(StorageListRow.Kind.BLACKLIST, null, named).label());
    }

    @Test
    void singleRowsCanBeRemovedIndividuallyAndOldRowsCannotClearNewColors() {
        storage.addWhitelistBlock(target);
        storage.addBlacklistBlock(next);
        List<StorageListRow> oldRows = rows();
        assertEquals(2, oldRows.size());
        assertEquals(target.toString(), oldRows.get(0).coordinates());
        assertEquals(StorageListRow.Kind.BLACKLIST, oldRows.get(1).kind());
        storage.addBlacklistBlock(target);
        assertEquals("LIST_CHANGED", oldRows.get(0).remove(storage).code);
        assertTrue(storage.isInBlacklist(target));
        assertTrue(oldRows.get(1).remove(storage).ok);
        assertFalse(storage.isInBlacklist(next));
        assertTrue(storage.isInBlacklist(target));
        assertTrue(rows().get(0).remove(storage).ok);
        assertTrue(rows().isEmpty());
        storage.addWhitelistBlock(target);
        assertTrue(rows().get(0).remove(storage).ok);
        assertFalse(storage.isInWhitelist(target));
    }

    @Test
    void clearingFromTheUiLeavesPassiveProtectionAndTheNeighborIntact() {
        storage.addPassiveRegion("保护", target, next);
        storage.addWhitelistRegion("仓储", target, next);
        assertEquals("NO_TARGET", storage.clearStorageBlock(null).code);
        assertTrue(storage.clearStorageBlock(target).ok);
        assertEquals("NOT_MARKED", storage.clearStorageBlock(target).code);
        assertFalse(storage.isInWhitelist(target));
        assertTrue(storage.isInWhitelist(next));
        assertTrue(storage.getPassiveBlockedRegions().get(0).contains(target));
        assertTrue(StorageAccessConfig.get().isManuallyBlocked(target));
        assertEquals(2, rows().size());
        assertEquals(StorageListRow.Kind.PASSIVE, rows().get(1).kind());
    }

    @Test
    void removingAndRestoringSingleBlocksAndBoxesDoesNotWriteLegacyRules() {
        var cfg = StorageAccessConfig.get();
        cfg.ensureLoadedFor("builder_rules_test", 0);
        cfg.setMachineMode(StorageAccessConfig.MachineMode.WHITELIST);
        cfg.setMachineRule(target, StorageAccessConfig.MachineRule.WHITELIST);
        storage.addWhitelistBlock(target);
        var area = new PassiveBlacklistStore.Region("A", target.x, target.y, target.z, next.x, next.y, next.z);
        cfg.setRemoved(List.of(target), true, true);
        assertTrue(cfg.removed(target, true));
        assertFalse(cfg.removed(target, false));
        cfg.setRemovedArea(area, false, true);
        assertTrue(cfg.removed(next, false));
        assertFalse(cfg.removed(next, true));
        cfg.setRemoved(List.of(target), true, false);
        assertTrue(cfg.removed(target, false));
        cfg.setRemovedArea(area, false, false);
        assertFalse(cfg.removed(target, true));
        assertFalse(cfg.removed(target, false));
        assertTrue(cfg.isInStorageWhitelist(target));
        assertEquals(StorageAccessConfig.MachineRule.WHITELIST, cfg.machineRule(target));
        assertEquals(StorageAccessConfig.MachineRule.DEFAULT, cfg.machineRule(next));
        assertFalse(cfg.isInStorageBlacklist(next));
    }

    @Test
    void removingOneMarkDoesNotEraseOverlappingMachineStorageOrProtectionRules() {
        StorageAccessConfig cfg = StorageAccessConfig.get();
        storage.addPassiveBlock(target);
        storage.addWhitelistBlock(target);
        cfg.setMachineRule(target, StorageAccessConfig.MachineRule.BLACKLIST);
        var all = StorageListRow.all(storage, cfg);
        assertEquals(3, all.size());
        var machine = all.stream().filter(row -> row.kind() == StorageListRow.Kind.MACHINE_DENY).findFirst().orElseThrow();
        var protection = all.stream().filter(row -> row.kind() == StorageListRow.Kind.PASSIVE).findFirst().orElseThrow();
        cfg.setMachineRule(target, StorageAccessConfig.MachineRule.WHITELIST);
        assertFalse(machine.remove(storage).ok);
        assertTrue(cfg.hasMachineWhitelist());
        assertTrue(protection.remove(storage).ok);
        assertFalse(storage.getPassiveBlockedBlocks().contains(target));
        assertTrue(storage.isInWhitelist(target));
        assertTrue(StorageListRow.all(storage, cfg).stream().filter(row -> row.kind() == StorageListRow.Kind.MACHINE_ALLOW)
                .findFirst().orElseThrow().remove(storage).ok);
        assertFalse(cfg.hasMachineWhitelist());
        assertTrue(storage.isInWhitelist(target));
    }

    @Test
    void renameAndDeleteTargetOnlyTheChosenRule() {
        var cfg = StorageAccessConfig.get();
        var allow = StorageAccessConfig.MachineRule.WHITELIST;
        cfg.setMachineRule(target, allow);
        var old = StorageListRow.all(storage, cfg).get(0);
        cfg.addMachineRegion(allow, "车间", target, next);
        assertFalse(old.rename(cfg, "旧单点"));
        assertFalse(old.remove(storage).ok);
        storage.addBlacklistRegion("原料", target, next);
        var rows = StorageListRow.all(storage, cfg);
        assertEquals(2, rows.size());
        for (var row : rows) {
            assertFalse(row.rename(cfg, "  "));
            assertTrue(row.rename(cfg, "新" + row.label()));
            assertFalse(row.remove(storage).ok);
        }
        rows = StorageListRow.all(storage, cfg);
        assertEquals("新原料", rows.get(0).label());
        assertEquals("新车间", rows.get(1).label());
        assertTrue(rows.get(1).remove(storage).ok);
        assertFalse(cfg.hasMachineWhitelist());
        assertTrue(storage.isInBlacklist(target));
    }

    @Test
    void removingAStaleRegionRowCannotDeleteThePieceThatTookItsIndex() {
        storage.addBlacklistRegion("仓储", target, next);
        StorageListRow original = rows().get(0);
        storage.addWhitelistBlock(target);
        assertEquals("LIST_CHANGED", original.remove(storage).code);
        assertTrue(storage.isInWhitelist(target));
        assertTrue(storage.isInBlacklist(next));
        StorageListRow remainder = rows().get(1);
        assertEquals("仓储", remainder.label());
        assertTrue(remainder.region().contains(next));
        assertFalse(remainder.region().contains(target));
        assertTrue(remainder.remove(storage).ok);
        assertFalse(storage.isInBlacklist(next));
        assertTrue(storage.isInWhitelist(target));
    }
}
