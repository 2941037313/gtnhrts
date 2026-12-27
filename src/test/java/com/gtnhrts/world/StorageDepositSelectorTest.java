package com.gtnhrts.world;

import com.gtnhrts.world.StationRegistry.StorageSelector;
import com.gtnhrts.world.StationRegistry.StorageSelector.DepositCandidate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class StorageDepositSelectorTest {
    private static final BlockPos3 FEET = new BlockPos3(0, 64, 0);
    private static final BlockPos3 NEAR = FEET.offset(2, 0, 0);
    private static final BlockPos3 FAR = FEET.offset(20, 0, 0);
    private static final BlockPos3 WIRELESS = WorldStation.AE2_WIRELESS_POS;

    @Test
    void signedPriorityWinsBeforeSimilarityOrWirelessRegardlessOfOrder(@TempDir Path dir) {
        var cfg = StorageAccessConfig.createIsolatedForTest(dir.resolve("priority.properties").toFile());
        var near = new DepositCandidate(NEAR, 54, 1);
        var far = new DepositCandidate(FAR, 1);
        var wireless = new DepositCandidate(WIRELESS, 9999, 1);
        cfg.setDepositPriority(NEAR, Integer.MIN_VALUE);
        cfg.setDepositPriority(FAR, Integer.MAX_VALUE);
        for (var choices : List.of(List.of(near, wireless, far), List.of(far, wireless, near))) {
            assertEquals(FAR, StorageSelector.selectByproductDeposit(choices, FEET, cfg));
            assertEquals(FAR, StorageSelector.selectBestDeposit(choices, FEET, 10, cfg));
        }
        cfg.setDepositPriority(FAR, -3);
        assertEquals(FAR, StorageSelector.selectByproductDeposit(List.of(near, far), FEET, cfg));
        assertEquals(WIRELESS, StorageSelector.selectByproductDeposit(List.of(near, far, wireless), FEET, cfg));
        assertEquals(NEAR, StorageSelector.selectByproductDeposit(List.of(near), FEET, cfg));
    }

    @Test
    void onlyByproductsFollowKnownItemsOutsideTheNearestRoom(@TempDir Path dir) {
        var cfg = StorageAccessConfig.createIsolatedForTest(dir.resolve("room.properties").toFile());
        var empty = new DepositCandidate(NEAR, 27);
        var matching = new DepositCandidate(FAR, 2, 1);
        var wireless = new DepositCandidate(WIRELESS, 9999);
        assertEquals(NEAR, StorageSelector.selectBestDeposit(List.of(empty, matching), FEET, 1, cfg));
        assertEquals(WIRELESS, StorageSelector.selectBestDeposit(List.of(wireless, matching), FEET, 1, cfg));
        for (var choices : List.of(List.of(empty, wireless, matching), List.of(matching, wireless, empty))) {
            assertEquals(FAR, StorageSelector.selectByproductDeposit(choices, FEET, cfg));
        }
        assertEquals(WIRELESS, StorageSelector.selectByproductDeposit(List.of(empty, wireless), FEET, cfg));
        assertEquals(WIRELESS, StorageSelector.selectByproductDeposit(
                List.of(matching, new DepositCandidate(WIRELESS, 9999, 1)), FEET, cfg));
    }

    @Test
    void sameKindUsesDistanceAndIgnoresUnusableSlots(@TempDir Path dir) {
        var cfg = StorageAccessConfig.createIsolatedForTest(dir.resolve("distance.properties").toFile());
        var near = new DepositCandidate(NEAR, 1, 1);
        var far = new DepositCandidate(FAR, 54, 1);
        var full = new DepositCandidate(FEET, 0, 1);
        cfg.setDepositPriority(FEET, 100);
        assertEquals(NEAR, StorageSelector.selectByproductDeposit(List.of(far, full, near), FEET, cfg));
        assertNull(StorageSelector.selectByproductDeposit(List.of(full), FEET, cfg));
    }
}
