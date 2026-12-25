package com.gtnhrts.world;

import com.gtnhrts.RtsConfig;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class WorkRangeTest {
    @TempDir Path dir;

    private StorageAccessConfig rules() {
        return StorageAccessConfig.createIsolatedForTest(dir.resolve("access.properties").toFile());
    }

    @Test void allFourSquareSizesArePersistedAndChangingRangePreservesVetoes() {
        assertEquals(List.of(3, 5, 7, 9), java.util.Arrays.stream(WorkRange.values()).map(range -> range.side).toList());
        assertEquals(List.of("48×48", "80×80", "112×112", "144×144"),
                java.util.Arrays.stream(WorkRange.values()).map(WorkRange::blockDimensions).toList());
        assertEquals(WorkRange.NINE, WorkRange.fromSaved(11));
        var feet = new BlockPos3(-1, 68, -16);
        var rules = rules();
        assertEquals(WorkRange.NINE, rules.workRange());
        var protectedBox = feet.offset(1, 0, 0);
        rules.setTransferMode(protectedBox, StorageAccessConfig.TransferMode.DEPOSIT_ONLY);
        rules.setRemoved(List.of(feet), false, true);
        for (var range : WorkRange.values()) {
            rules.setWorkRange(range);
            rules = rules();
            assertEquals(range, rules.workRange());
            assertFalse(rules.isStationPermitted(feet, feet));
            assertFalse(rules.isStorageReadable(protectedBox, feet));
            assertTrue(rules.isStorageWritable(protectedBox, feet));
            int x = range.firstBlock(feet.x), z = range.lastBlock(feet.z);
            assertEquals(range.side * 16, range.lastBlock(feet.x) - x + 1);
            var corner = new BlockPos3(x, 190, z);
            assertTrue(rules.isStationPermitted(corner, feet));
            assertTrue(rules.isStorageReadable(corner, feet));
            assertFalse(rules.isStationPermitted(corner.offset(-1, 0, 0), feet));
            assertFalse(rules.isStorageReadable(corner.offset(0, 0, 1), feet));
        }
    }

    @Test void olderSaveKeepsItsSmallerLimitUntilExplicitlyChanged() throws Exception {
        java.nio.file.Files.writeString(dir.resolve("access.properties"), "workRadius=8\nradius=8\n");
        var rules = rules();
        var feet = new BlockPos3(0, 64, 0);
        var chest = feet.offset(10, 0, 0);
        assertEquals(WorkRange.NINE, rules.workRange());
        assertFalse(rules.isStorageReadable(chest, feet));
        assertFalse(rules.isStationPermitted(chest, feet));
        rules.setWorkRange(WorkRange.THREE);
        assertTrue(rules().isStorageReadable(chest, feet));
        assertTrue(rules().isStationPermitted(chest, feet));
    }

    @Test void oldConfigFileLimitCannotComeBackAfterSelectingAndReloadingAChunkRange() {
        int original = RtsConfig.stationScanRadius;
        try {
            RtsConfig.stationScanRadius = 8;
            var feet = new BlockPos3(0, 60, 0);
            var machine = feet.offset(10, 0, 0);
            var rules = rules();
            assertFalse(rules.isStationPermitted(machine, feet));
            rules.setWorkRange(WorkRange.THREE);
            assertTrue(rules().isStationPermitted(machine, feet));
            assertEquals(8, RtsConfig.stationScanRadius);
        } finally {
            RtsConfig.stationScanRadius = original;
        }
    }

    @Test void defaultNineChunksIncludeCornersAndStopAtTheFirstBlockOfTheNextChunk() {
        var rules = rules();
        for (int x : new int[] {-17, -16, -1, 0, 15, 16}) {
            var feet = new BlockPos3(x, 64, 0);
            int first = (Math.floorDiv(x, 16) - 4) * 16;
            for (int z : new int[] {-64, 79}) {
                for (int inside : new int[] {first, first + 143}) {
                    var pos = new BlockPos3(inside, 64, z);
                    assertTrue(rules.isStorageReadable(pos, feet));
                    assertTrue(rules.isStationPermitted(pos, feet));
                }
                for (int outside : new int[] {first - 1, first + 144}) {
                    var pos = new BlockPos3(outside, 64, z);
                    assertFalse(rules.isStorageReadable(pos, feet), pos.toString());
                    assertFalse(rules.isStationPermitted(pos, feet), pos.toString());
                }
            }
        }
    }

    @Test void sevenChunkSaveKeepsItsBoundaryAndNewWorldUsesNine() throws Exception {
        java.nio.file.Files.writeString(dir.resolve("access.properties"), "workChunks=7\nradius=96\nverticalRadius=0\n");
        var rules = rules();
        var feet = new BlockPos3(13, 68, 71);
        var outerRing = feet.offset(64, 0, 0);
        assertEquals(WorkRange.SEVEN, rules.workRange());
        assertFalse(rules.isStationPermitted(outerRing, feet));
        assertFalse(rules.isStorageReadable(outerRing, feet));
        var fresh = StorageAccessConfig.createIsolatedForTest(dir.resolve("new-world.properties").toFile());
        assertEquals(WorkRange.NINE, fresh.workRange());
        assertTrue(fresh.isStationPermitted(outerRing, feet));
        assertTrue(fresh.isStorageReadable(outerRing, feet));
        assertEquals(WorkRange.SEVEN, rules().workRange());
    }

    @Test void doubleChestCannotExposeItsOutOfRangeHalf() {
        var rules = rules();
        var feet = new BlockPos3(15, 65, 0);
        var a = new BlockPos3(79, 65, 0);
        var b = a.offset(1, 0, 0);
        rules.rememberChestPartner(a, b);
        assertFalse(rules.isStorageReadable(a, feet));
        assertFalse(rules.isStorageWritable(b, feet));
        assertTrue(rules.isStorageReadable(a, feet.offset(1, 0, 0)));
        assertTrue(rules.isStorageReadable(WorldStation.AE2_WIRELESS_POS, feet));
    }
}
