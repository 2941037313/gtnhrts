package com.gtnhrts.world;

import com.gtnhrts.world.StorageAccessConfig.TransferMode;
import com.gtnhrts.world.StationRegistry.StorageSelector;
import com.gtnhrts.world.StationRegistry.StorageSelector.DepositCandidate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StorageTransferModeTest {
    private static final BlockPos3 CHEST = new BlockPos3(1, 64, 1);
    private static final BlockPos3 OTHER = new BlockPos3(2, 64, 1);

    @Test
    void workspaceMarksBothHalvesAndPreservesTransferModeAndRemoval(@TempDir Path dir) {
        File file = dir.resolve("chests.properties").toFile();
        var cfg = StorageAccessConfig.createIsolatedForTest(file);
        cfg.rememberChestPartner(CHEST, OTHER);
        cfg.setTransferMode(OTHER, TransferMode.DEPOSIT_ONLY);
        cfg.setFilterMode(StorageAccessConfig.StorageFilterMode.WHITELIST);
        cfg.markStorage(CHEST, true);
        assertTrue(cfg.isStorageWritable(OTHER, CHEST));
        assertFalse(cfg.isStorageReadable(CHEST, CHEST));
        cfg.markStorage(OTHER, false);
        assertTrue(cfg.isInStorageBlacklist(CHEST));
        assertFalse(cfg.isInStorageWhitelist(OTHER));
        assertFalse(cfg.isStorageWritable(CHEST, CHEST));
        cfg.setRemoved(java.util.Set.of(CHEST), true, true);
        cfg.markStorage(OTHER, true);
        cfg = StorageAccessConfig.createIsolatedForTest(file);
        assertTrue(cfg.isInStorageWhitelist(CHEST));
        assertTrue(cfg.isInStorageWhitelist(OTHER));
        assertFalse(cfg.isStorageWritable(CHEST, CHEST));
        assertTrue(cfg.isRemovedHere(CHEST, true));
        assertEquals(TransferMode.DEPOSIT_ONLY, cfg.transferMode(CHEST));
    }

    @Test
    void priorityIsPerWorldAndDoesNotGrantPermissionOrSelectFullStorage(@TempDir Path dir) {
        File file = dir.resolve("box.properties").toFile();
        var cfg = StorageAccessConfig.createIsolatedForTest(file);
        cfg.rememberChestPartner(CHEST, OTHER);
        cfg.setDepositPriority(OTHER, Integer.MAX_VALUE);
        var near = CHEST.offset(30, 0, 0);
        cfg.setDepositPriority(near, Integer.MIN_VALUE);
        cfg = StorageAccessConfig.createIsolatedForTest(file);
        assertEquals(Integer.MAX_VALUE, cfg.depositPriority(CHEST));
        assertEquals(Integer.MAX_VALUE, cfg.depositPriority(OTHER));
        assertEquals(Integer.MIN_VALUE, cfg.depositPriority(near));
        assertTrue(cfg.compareDepositPriority(CHEST, near) < 0);
        assertTrue(cfg.compareDepositPriority(near, CHEST) > 0);
        assertEquals(0, cfg.compareDepositPriority(CHEST, OTHER));
        var wireless = new DepositCandidate(WorldStation.AE2_WIRELESS_POS, 9999);
        var close = new DepositCandidate(near, 54, 9);
        var preferred = new DepositCandidate(CHEST, 1);
        assertEquals(CHEST, StorageSelector.selectBestDeposit(List.of(wireless, close, preferred), near, 12, cfg));
        assertEquals(CHEST, StorageSelector.selectBestDeposit(List.of(preferred, close, wireless), near, 12, cfg));
        assertEquals(WorldStation.AE2_WIRELESS_POS, StorageSelector.selectBestDeposit(
                List.of(close, wireless, new DepositCandidate(CHEST, 0)), near, 12, cfg));
        assertEquals(CHEST, StorageSelector.considerMergeOnly(near, List.of(preferred), near, cfg));
        assertEquals(CHEST, StorageSelector.considerMergeOnly(CHEST, List.of(close), near, cfg));
        assertEquals(near, StorageSelector.considerMergeOnly(near, List.of(), near, cfg));
        assertEquals(CHEST, StorageSelector.considerMergeOnly(null, List.of(preferred), near, cfg));
        assertNull(StorageSelector.considerMergeOnly(null, List.of(), near, cfg));
        cfg.setTransferMode(CHEST, TransferMode.FETCH_ONLY);
        assertFalse(cfg.isStorageWritable(CHEST, CHEST));
        assertEquals(0, StorageAccessConfig.createIsolatedForTest(
                dir.resolve("other.properties").toFile()).depositPriority(CHEST));
    }

    @Test
    void numericPrioritiesMigratePointByPointAndZeroRemovesTheOverride(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("priorities.properties");
        Files.writeString(file, "preferredDeposit=1,64,1;3,64,1;4,64,1\n"
                + "deferredDeposit=2,64,1;3,64,1;5,64,1\n"
                + "depositPriority.4,64,1=-800\ndepositPriority.5,64,1=0\n"
                + "depositPriority.-6,64,-1=+563\ndepositPriority.2,64,1=2147483648\n"
                + "depositPriority.bad=7\nnoDeposit=1,64,1\n");
        var cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertEquals(1, cfg.depositPriority(CHEST));
        assertEquals(-1, cfg.depositPriority(OTHER));
        assertEquals(1, cfg.depositPriority(CHEST.offset(2, 0, 0)));
        assertEquals(-800, cfg.depositPriority(CHEST.offset(3, 0, 0)));
        assertEquals(0, cfg.depositPriority(CHEST.offset(4, 0, 0)));
        assertEquals(563, cfg.depositPriority(new BlockPos3(-6, 64, -1)));
        cfg.rememberChestPartner(CHEST, OTHER);
        assertEquals(1, cfg.depositPriority(OTHER));
        cfg.setDepositPriority(OTHER, 0);
        cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertEquals(0, cfg.depositPriority(CHEST));
        assertEquals(0, cfg.depositPriority(OTHER));
        assertEquals(1, cfg.depositPriority(CHEST.offset(2, 0, 0)));
        assertEquals(-800, cfg.depositPriority(CHEST.offset(3, 0, 0)));
        assertEquals(563, cfg.depositPriority(new BlockPos3(-6, 64, -1)));
        assertFalse(cfg.isStorageWritable(CHEST, CHEST));
        assertFalse(Files.readString(file).contains("preferredDeposit="));
        assertFalse(Files.readString(file).contains("deferredDeposit="));
    }

    @Test
    void mixedSelectionKeepsUntouchedDirectionsAndPrioritiesAcrossReload(@TempDir Path dir) {
        var file = dir.resolve("mixed.properties").toFile();
        var cfg = StorageAccessConfig.createIsolatedForTest(file);
        var barrel = CHEST.offset(3, 0, 0);
        cfg.rememberChestPartner(CHEST, OTHER);
        cfg.setTransferMode(CHEST, TransferMode.FETCH_ONLY);
        cfg.setTransferMode(barrel, TransferMode.DEPOSIT_ONLY);
        cfg.setDepositPriority(CHEST, 18);
        cfg.setDepositPriority(barrel, -42);
        int before = cfg.getRevision();
        assertTrue(cfg.setStorageOptions(List.of(CHEST, barrel), true, null, null));
        assertEquals(before + 1, cfg.getRevision());
        assertEquals(TransferMode.FETCH_ONLY, cfg.transferMode(OTHER));
        assertEquals(TransferMode.DEFAULT, cfg.transferMode(barrel));
        assertTrue(cfg.setStorageOptions(List.of(OTHER, barrel), null, false, null));
        cfg = StorageAccessConfig.createIsolatedForTest(file);
        for (var part : List.of(CHEST, OTHER, barrel)) {
            assertEquals(TransferMode.FETCH_ONLY, cfg.transferMode(part));
            assertEquals(part.equals(barrel) ? -42 : 18, cfg.depositPriority(part));
        }
        assertFalse(cfg.setStorageOptions(List.of(CHEST, barrel), null, null, null));
    }

    @Test
    void batchEditsBothHalvesOnceAndKeepsUntouchedFields(@TempDir Path dir) {
        var file = dir.resolve("batch.properties").toFile();
        var cfg = StorageAccessConfig.createIsolatedForTest(file);
        var barrel = CHEST.offset(3, 0, 0);
        cfg.setDepositPriority(OTHER, -95);
        cfg.rememberChestPartner(CHEST, OTHER);
        assertEquals(-95, cfg.depositPriority(CHEST));
        var targets = List.of(CHEST, OTHER, barrel, OTHER);
        int before = cfg.getRevision();
        assertTrue(cfg.setStorageOptions(targets, TransferMode.FETCH_ONLY, null));
        assertEquals(before + 1, cfg.getRevision());
        assertEquals(-95, cfg.depositPriority(CHEST));
        assertEquals(0, cfg.depositPriority(barrel));
        assertTrue(cfg.setStorageOptions(targets, null, -26));
        assertFalse(cfg.setStorageOptions(List.of(CHEST, WorldStation.AE2_WIRELESS_POS), TransferMode.DEFAULT, 0));
        cfg = StorageAccessConfig.createIsolatedForTest(file);
        for (var part : targets) {
            assertEquals(-26, cfg.depositPriority(part));
            assertEquals(TransferMode.FETCH_ONLY, cfg.transferMode(part));
        }
    }

    @Test
    void legacySingleSettersStillSupportTransientStateButBatchSaveRequiresAWorld() {
        var cfg = StorageAccessConfig.createIsolatedForTest(null);
        cfg.setTransferMode(CHEST, TransferMode.FETCH_ONLY);
        cfg.setDepositPriority(CHEST, -7);
        assertFalse(cfg.setStorageOptions(List.of(CHEST), TransferMode.DEFAULT, 0));
        assertEquals(TransferMode.FETCH_ONLY, cfg.transferMode(CHEST));
        assertEquals(-7, cfg.depositPriority(CHEST));
        assertFalse(cfg.setOnlyListedStorage(true));
        assertFalse(cfg.onlyListedStorage());
        assertFalse(cfg.setStorageListed(CHEST, true));
        assertFalse(cfg.isInStorageWhitelist(CHEST));
    }

    @Test
    void failedBatchWriteRestoresEachHalfOfAnOlderDoubleChest(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("access.properties");
        var cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        cfg.setTransferMode(CHEST, TransferMode.FETCH_ONLY);
        cfg.setDepositPriority(OTHER, -19);
        cfg.rememberChestPartner(CHEST, OTHER);
        Files.delete(file);
        Files.createDirectory(file);
        Files.createFile(file.resolve("occupied"));
        assertFalse(cfg.setStorageOptions(List.of(CHEST), TransferMode.DEPOSIT_ONLY, 51));
        cfg.rememberChestPartner(CHEST, null);
        assertEquals(0, cfg.depositPriority(CHEST));
        assertEquals(-19, cfg.depositPriority(OTHER));
        assertEquals(TransferMode.FETCH_ONLY, cfg.transferMode(CHEST));
        assertEquals(TransferMode.DEFAULT, cfg.transferMode(OTHER));
    }

    @Test
    void storageSwitchOnlyLimitsPhysicalStorageAndKeepsCurrentMachineAccess(@TempDir Path dir) {
        var file = dir.resolve("switch.properties").toFile();
        var cfg = StorageAccessConfig.createIsolatedForTest(file);
        assertFalse(cfg.onlyListedStorage());
        assertTrue(cfg.isStorageReadable(CHEST, CHEST));
        assertTrue(cfg.setOnlyListedStorage(true));
        assertTrue(cfg.onlyListedStorage());
        assertFalse(cfg.isStorageReadable(CHEST, CHEST));
        assertFalse(cfg.isStorageWritable(CHEST, CHEST));
        assertTrue(cfg.isStationPermitted(CHEST, CHEST));
        assertFalse(cfg.linkedMachinesOnlyListed());
        assertTrue(cfg.isStorageReadable(WorldStation.AE2_WIRELESS_POS, CHEST));
        assertTrue(cfg.isStorageReadable(new BlockPos3(1, WorldStation.VIRTUAL_BACKPACK_Y, 0), CHEST));
        assertTrue(cfg.setStorageListed(CHEST, true));
        cfg.setTransferMode(CHEST, TransferMode.DEPOSIT_ONLY);
        cfg = StorageAccessConfig.createIsolatedForTest(file);
        assertTrue(cfg.onlyListedStorage());
        assertFalse(cfg.isStorageReadable(CHEST, CHEST));
        assertTrue(cfg.isStorageWritable(CHEST, CHEST));
        assertFalse(cfg.isStorageReadable(OTHER, CHEST));
        assertTrue(cfg.isStationPermitted(OTHER, CHEST));
        assertTrue(cfg.setOnlyListedStorage(false));
        assertTrue(cfg.isStorageReadable(OTHER, CHEST));
        assertFalse(cfg.isStorageReadable(CHEST, CHEST));
        assertTrue(cfg.isInStorageWhitelist(CHEST));
    }

    @Test
    void pairedStorageChecksTheWholeLegacyRadiusBeforeOfferingOrUsingIt(@TempDir Path dir) {
        var cfg = StorageAccessConfig.createIsolatedForTest(dir.resolve("radius.properties").toFile());
        var feet = new BlockPos3(0, 64, 0);
        var edge = feet.offset(4, 0, 0);
        var outside = feet.offset(5, 0, 0);
        cfg.setStorageScanRadius(4);
        cfg.setDepositPriority(edge, Integer.MAX_VALUE);
        assertTrue(cfg.isStorageWritable(edge, feet));
        cfg.rememberChestPartner(edge, outside);
        for (var part : List.of(edge, outside)) {
            assertFalse(cfg.isStorageReadable(part, feet));
            assertFalse(cfg.isStorageWritable(part, feet));
        }
        assertTrue(cfg.setOnlyListedStorage(true));
        var box = WorldStation.storage(edge, "Edge");
        assertEquals(StorageAccessConfig.Access.OUT_OF_RANGE, cfg.stationAccess(box, feet));
        assertEquals(0, cfg.allowUnlisted(List.of(box), feet));
        var closer = feet.offset(1, 0, 0);
        assertEquals(1, cfg.allowUnlisted(List.of(box), closer));
        assertTrue(cfg.isStorageWritable(edge, closer));
        assertFalse(cfg.isStorageWritable(edge, feet));
        assertTrue(cfg.setOnlyListedStorage(false));
        assertFalse(cfg.isStorageWritable(edge, feet));
    }

    @Test
    void deletingOneOldEntryCannotReopenTheOtherHalfThroughTheNewSwitch(@TempDir Path dir) {
        var file = dir.resolve("half.properties").toFile();
        var cfg = StorageAccessConfig.createIsolatedForTest(file);
        cfg.rememberChestPartner(CHEST, OTHER);
        assertTrue(cfg.setOnlyListedStorage(true));
        assertTrue(cfg.setStorageListed(CHEST, true));
        assertTrue(cfg.removeMark(StorageAccessConfig.MarkList.STORAGE_ALLOW, OTHER, null));
        cfg = StorageAccessConfig.createIsolatedForTest(file);
        cfg.rememberChestPartner(CHEST, OTHER);
        assertTrue(cfg.isInStorageWhitelist(CHEST));
        assertFalse(cfg.isInStorageWhitelist(OTHER));
        for (var part : List.of(CHEST, OTHER)) {
            assertFalse(cfg.isStorageReadable(part, CHEST));
            assertFalse(cfg.isStorageWritable(part, CHEST));
        }
        var a = WorldStation.storage(CHEST, "left");
        var b = WorldStation.storage(OTHER, "right");
        assertEquals(StorageAccessConfig.Access.NOT_LISTED, cfg.stationAccess(a, CHEST));
        assertEquals(1, cfg.allowUnlisted(List.of(b, a, b), CHEST));
        assertTrue(cfg.isStorageReadable(OTHER, CHEST));
        assertTrue(cfg.isStorageWritable(CHEST, CHEST));
        assertTrue(cfg.setStorageListed(OTHER, false));
        assertTrue(cfg.getWhitelistPositions().isEmpty());
        assertFalse(cfg.isStorageWritable(CHEST, CHEST));
    }

    @Test
    void legacyLinkedWhitelistStaysOnMachinesAcrossStorageToggleAndBatchGrant(@TempDir Path dir) throws Exception {
        var file = dir.resolve("legacy.properties");
        Files.writeString(file, "mode=WHITELIST\nwhitelistBlocks=1,64,1\nblacklistBlocks=1,65,1\n"
                + "allowAe2WirelessInWhitelistMode=false\n");
        var cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertTrue(cfg.onlyListedStorage());
        assertTrue(cfg.linkedMachinesOnlyListed());
        assertFalse(cfg.isStorageReadable(WorldStation.AE2_WIRELESS_POS, CHEST));
        assertTrue(cfg.setOnlyListedStorage(false));
        assertTrue(cfg.isStorageReadable(OTHER, CHEST));
        assertFalse(cfg.isStationPermitted(OTHER, CHEST));
        assertTrue(cfg.isStationPermitted(CHEST, CHEST));
        assertFalse(cfg.isStorageReadable(CHEST.up(), CHEST));
        assertFalse(cfg.isStorageReadable(WorldStation.AE2_WIRELESS_POS, CHEST));
        assertTrue(cfg.setOnlyListedStorage(true));
        assertTrue(cfg.setStorageListed(CHEST, false));
        assertEquals(1, cfg.allowUnlisted(List.of(WorldStation.storage(OTHER, "B")), CHEST));
        cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertTrue(cfg.isStationPermitted(CHEST, CHEST));
        assertFalse(cfg.isStationPermitted(OTHER, CHEST));
        assertFalse(cfg.isStorageReadable(CHEST, CHEST));
        assertTrue(cfg.isStorageReadable(OTHER, CHEST));
        assertFalse(cfg.setStorageListed(CHEST.up(), true));
        assertTrue(cfg.isInStorageBlacklist(CHEST.up()));
    }

    @Test
    void restoringFormerlyLinkedMachinesLeavesNewStoragePolicyAndBothVetoesInForce(@TempDir Path dir) throws Exception {
        var file = dir.resolve("separate.properties");
        Files.writeString(file, "mode=WHITELIST\nwhitelistBlocks=1,64,1\nblacklistBlocks=1,65,1\n"
                + "machineBlacklist=2,65,1\nallowAe2WirelessInWhitelistMode=false\n");
        var cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertTrue(cfg.sharedDeviceRestriction());
        assertFalse(cfg.restoreMachineRestriction());
        assertTrue(cfg.setOnlyListedStorage(false));
        assertFalse(cfg.sharedDeviceRestriction());
        assertTrue(cfg.linkedMachinesOnlyListed());
        assertTrue(cfg.isStorageReadable(OTHER, CHEST));
        assertFalse(cfg.isStationPermitted(OTHER, CHEST));
        assertTrue(cfg.setOnlyListedStorage(true));
        assertFalse(cfg.sharedDeviceRestriction());
        assertTrue(cfg.restoreMachineRestriction());
        cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertEquals(StorageAccessConfig.MachineMode.LINKED, cfg.getMachineMode());
        assertFalse(cfg.sharedDeviceRestriction());
        assertFalse(cfg.linkedMachinesOnlyListed());
        assertTrue(cfg.isStationPermitted(OTHER, CHEST));
        assertFalse(cfg.isStationPermitted(CHEST.up(), CHEST));
        assertFalse(cfg.isStationPermitted(OTHER.up(), CHEST));
        assertTrue(cfg.onlyListedStorage());
        assertTrue(cfg.isStorageReadable(CHEST, CHEST));
        assertFalse(cfg.isStorageReadable(OTHER, CHEST));
        assertFalse(cfg.isStorageReadable(WorldStation.AE2_WIRELESS_POS, CHEST));
        assertFalse(cfg.restoreMachineRestriction());
    }

    @Test
    void restoringIndependentMachinesLeavesStorageSwitchEnabled(@TempDir Path dir) {
        var file = dir.resolve("independent.properties").toFile();
        var cfg = StorageAccessConfig.createIsolatedForTest(file);
        cfg.setMachineMode(StorageAccessConfig.MachineMode.WHITELIST);
        cfg.setMachineRule(CHEST, StorageAccessConfig.MachineRule.BLACKLIST);
        assertTrue(cfg.setOnlyListedStorage(true));
        assertFalse(cfg.isStationPermitted(OTHER, CHEST));
        assertTrue(cfg.restoreMachineRestriction());
        cfg = StorageAccessConfig.createIsolatedForTest(file);
        assertEquals(StorageAccessConfig.MachineMode.BLACKLIST, cfg.getMachineMode());
        assertFalse(cfg.isStationPermitted(CHEST, CHEST));
        assertTrue(cfg.isStationPermitted(OTHER, CHEST));
        assertTrue(cfg.onlyListedStorage());
        assertFalse(cfg.isStorageReadable(OTHER, CHEST));
    }

    @Test
    void editingHybridChestCutsOnlyBothHalvesAndPreservesAllVetoes(@TempDir Path dir) throws Exception {
        var file = dir.resolve("hybrid.properties");
        Files.writeString(file, "mode=HYBRID\nhybridIncludeInRange=false\nwhitelistRegionCount=1\n"
                + "whitelistRegion.0.box=1,64,1,3,64,1\nwhitelistRegion.0.label=Row\n");
        var cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertTrue(cfg.onlyListedStorage());
        var last = OTHER.offset(1, 0, 0);
        cfg.rememberChestPartner(CHEST, OTHER);
        cfg.setRemoved(List.of(OTHER), true, true);
        assertTrue(cfg.setStorageListed(CHEST, false));
        assertFalse(cfg.isInStorageWhitelist(CHEST));
        assertFalse(cfg.isInStorageWhitelist(OTHER));
        assertTrue(cfg.removed(OTHER, true));
        assertTrue(cfg.removed(CHEST, true));
        assertTrue(cfg.isInStorageWhitelist(last));
        assertTrue(cfg.removeMark(StorageAccessConfig.MarkList.STORAGE_ALLOW, null, cfg.getWhitelistRegions().get(0)));
        cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertTrue(cfg.onlyListedStorage());
        assertFalse(cfg.hasAnyWhitelistEntries());
        assertTrue(cfg.isWhitelistCovered());
        assertFalse(cfg.isStorageReadable(last, CHEST));
        assertFalse(cfg.isStationPermitted(last.up(), CHEST));
        assertTrue(cfg.isStationPermitted(CHEST, CHEST));
        assertTrue(cfg.isStationPermitted(last, CHEST));
        assertTrue(cfg.setOnlyListedStorage(false));
        assertTrue(cfg.isStorageReadable(last, CHEST));
        assertFalse(cfg.isStorageReadable(CHEST, CHEST));
        assertFalse(cfg.isStationPermitted(last.up(), CHEST));
    }

    @Test
    void oldHybridDefaultAndCoveredEmptyListRemainDistinct(@TempDir Path dir) throws Exception {
        var file = dir.resolve("empty.properties");
        Files.writeString(file, "mode=HYBRID\n");
        var cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertFalse(cfg.onlyListedStorage());
        assertTrue(cfg.setStorageListed(CHEST, true));
        assertFalse(cfg.onlyListedStorage());
        assertTrue(cfg.isStorageReadable(OTHER, CHEST));
        assertTrue(cfg.isStationPermitted(OTHER, CHEST));
        assertTrue(cfg.setOnlyListedStorage(true));
        assertFalse(cfg.isStorageReadable(OTHER, CHEST));
        assertTrue(cfg.isStationPermitted(OTHER, CHEST));
        Files.writeString(file, "mode=HYBRID\nwhitelistCovered=true\n");
        cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertTrue(cfg.onlyListedStorage());
        assertFalse(cfg.isStorageReadable(OTHER, CHEST));
        assertTrue(cfg.setOnlyListedStorage(false));
        cfg = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertFalse(cfg.onlyListedStorage());
        assertTrue(cfg.isStorageReadable(OTHER, CHEST));
        assertFalse(cfg.isStationPermitted(OTHER, CHEST));
    }

    @Test
    void optInSettingsSurviveReloadWithoutChangingOtherChests(@TempDir Path dir) {
        File file = dir.resolve("first.properties").toFile();
        StorageAccessConfig cfg = StorageAccessConfig.createIsolatedForTest(file);
        assertTrue(cfg.isStorageReadable(CHEST, CHEST));
        assertTrue(cfg.isStorageWritable(CHEST, CHEST));
        cfg.setTransferMode(CHEST, TransferMode.FETCH_ONLY);
        cfg.setTransferMode(OTHER, TransferMode.DEPOSIT_ONLY);

        cfg = StorageAccessConfig.createIsolatedForTest(file);
        assertTrue(cfg.isStorageReadable(CHEST, CHEST));
        assertFalse(cfg.isStorageWritable(CHEST, CHEST));
        assertFalse(cfg.isStorageReadable(OTHER, CHEST));
        assertTrue(cfg.isStorageWritable(OTHER, CHEST));
        cfg.setTransferMode(CHEST, TransferMode.DISABLED);
        assertFalse(cfg.isStorageReadable(CHEST, CHEST));
        assertFalse(cfg.isStorageWritable(CHEST, CHEST));
        assertTrue(cfg.isPublicStationPermitted(WorldStation.storage(CHEST, "箱子"), CHEST));
        cfg.setTransferMode(CHEST, TransferMode.DEFAULT);
        assertTrue(cfg.isStorageReadable(CHEST, CHEST));
        assertTrue(cfg.isStorageWritable(CHEST, CHEST));
        assertEquals(TransferMode.DEFAULT, StorageAccessConfig.createIsolatedForTest(
                dir.resolve("other.properties").toFile()).transferMode(OTHER));
    }

    @Test
    void cannotBypassBlacklistOrUseOtherHalfOfDoubleChest(@TempDir Path dir) {
        StorageAccessConfig cfg = StorageAccessConfig.createIsolatedForTest(dir.resolve("filter.properties").toFile());
        cfg.setTransferMode(CHEST, TransferMode.FETCH_ONLY);
        cfg.rememberChestPartner(CHEST, OTHER);
        assertFalse(cfg.isStorageWritable(OTHER, CHEST));
        cfg.setTransferMode(OTHER, TransferMode.DEPOSIT_ONLY);
        assertFalse(cfg.isStorageReadable(CHEST, CHEST));
        assertTrue(cfg.isStorageWritable(CHEST, CHEST));
        cfg.addBlacklistBlock(OTHER);
        cfg.setTransferMode(CHEST, TransferMode.DEFAULT);
        assertFalse(cfg.isStorageReadable(CHEST, CHEST));
        assertFalse(cfg.isStorageWritable(CHEST, CHEST));
        assertFalse(cfg.isStorageWritable(OTHER, CHEST));
    }

    @Test
    void directPutHonorsRestrictionsAndWhitelistCannotOverrideThem(@TempDir Path dir) {
        StorageAccessConfig cfg = StorageAccessConfig.createIsolatedForTest(dir.resolve("filter.properties").toFile());
        cfg.setFilterMode(StorageAccessConfig.StorageFilterMode.WHITELIST);
        cfg.addWhitelistBlock(CHEST);
        cfg.setTransferMode(CHEST, TransferMode.FETCH_ONLY);
        assertFalse(cfg.canPutDirectly(CHEST));
        assertFalse(cfg.isStorageWritable(CHEST, CHEST));
        assertTrue(cfg.isStorageReadable(CHEST, CHEST));
        cfg.setTransferMode(OTHER, TransferMode.DEPOSIT_ONLY);
        assertFalse(cfg.isStorageWritable(OTHER, CHEST));
        cfg.setTransferMode(CHEST, TransferMode.DEFAULT);
        assertTrue(cfg.canPutDirectly(CHEST));
        cfg.addBlacklistBlock(CHEST);
        assertFalse(cfg.canPutDirectly(CHEST));
    }

    @Test
    void dedicatedWasteTankSurvivesReloadAndRespectsTransferLocks(@TempDir Path dir) {
        File file = dir.resolve("tank.properties").toFile();
        StorageAccessConfig cfg = StorageAccessConfig.createIsolatedForTest(file);
        cfg.setDisposalTank(CHEST);
        cfg = StorageAccessConfig.createIsolatedForTest(file);
        assertEquals(CHEST, cfg.disposalTank());
        assertFalse(cfg.isStorageReadable(CHEST, CHEST));
        assertFalse(cfg.isStorageWritable(CHEST, CHEST));
        assertTrue(cfg.canDisposeInto(CHEST, CHEST));
        assertFalse(cfg.canDisposeInto(OTHER, CHEST));
        cfg.setTransferMode(CHEST, TransferMode.FETCH_ONLY);
        assertFalse(cfg.canDisposeInto(CHEST, CHEST));
        cfg.setDisposalTank(null);
        assertNull(StorageAccessConfig.createIsolatedForTest(file).disposalTank());
        assertTrue(cfg.isStorageReadable(CHEST, CHEST));
    }
}
