package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.RegionDrawDraft;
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
        RegionDrawDraft.clear();
        StorageAccessConfig.get().clearMemory();
        PassiveBlacklistStore.get().clearAllInMemory();
    }

    private List<StorageListRow> rows() {
        return StorageListRow.from(storage.getConfig(), storage.getPassiveBlockedRegions());
    }

    @Test
    void rightClickOnlyClearsSingleStorageMarksAndNeverCancelsABoxByEditingIt() {
        for (String kind : List.of("whitelist", "blacklist")) {
            assertTrue(HudLogic.shouldClearStorageBlock(1, kind, false));
            assertFalse(HudLogic.shouldClearStorageBlock(0, kind, false));
            assertFalse(HudLogic.shouldClearStorageBlock(1, kind, true));
            assertTrue(HudLogic.isAreaBoxMode("REGION", "", false, "SINGLE", kind, true));
        }
        assertFalse(HudLogic.shouldClearStorageBlock(1, "passive", false));
        assertFalse(HudLogic.shouldClearStorageBlock(1, "line", false));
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
    void builderEditsOnlyTheSelectedListForSingleBlocksAndBoxes() {
        var cfg = StorageAccessConfig.get();
        cfg.ensureLoadedFor("builder_rules_test", 0);
        cfg.setMachineMode(StorageAccessConfig.MachineMode.WHITELIST);
        var machine = StorageListRow.Kind.MACHINE_ALLOW;
        var storageRule = StorageListRow.Kind.WHITELIST;
        machine.editBlock(target, false);
        assertEquals(StorageAccessConfig.MachineRule.WHITELIST, cfg.machineRule(target));
        assertFalse(cfg.isInStorageWhitelist(target));
        storageRule.editBlock(target, false);
        machine.editBlock(target, true);
        assertTrue(cfg.isInStorageWhitelist(target));
        assertEquals(StorageAccessConfig.MachineRule.DEFAULT, cfg.machineRule(target));
        var deny = StorageListRow.Kind.MACHINE_DENY;
        RegionDrawDraft.beginStorageRegion(deny.target, "排除区");
        assertTrue(RegionDrawDraft.commitActive(target, next).ok);
        assertEquals(StorageAccessConfig.MachineRule.BLACKLIST, cfg.machineRule(next));
        assertFalse(cfg.isInStorageBlacklist(next));
        storageRule.editBlock(target, true);
        assertEquals(StorageAccessConfig.MachineRule.BLACKLIST, cfg.machineRule(target));
        assertFalse(cfg.isInStorageWhitelist(target));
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
