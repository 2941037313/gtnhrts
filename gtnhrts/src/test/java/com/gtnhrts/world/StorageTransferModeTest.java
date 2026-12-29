package com.gtnhrts.world;

import com.gtnhrts.world.StorageAccessConfig.TransferMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class StorageTransferModeTest {
    private static final BlockPos3 CHEST = new BlockPos3(1, 64, 1);
    private static final BlockPos3 OTHER = new BlockPos3(2, 64, 1);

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
