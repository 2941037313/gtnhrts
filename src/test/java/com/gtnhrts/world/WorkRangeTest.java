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

    @Test void productionKeepsBothEndsOfTheWorkshopThroughWalkingRescansAndQueueAdvance() {
        var rules = rules();
        var start = new BlockPos3(0, 64, 0);
        var west = start.offset(-40, 0, 0);
        var east = start.offset(40, 0, 0);
        var outside = start.offset(80, 0, 0);
        rules.setWorkRadius(56);
        assertTrue(rules.addWorkArea("双机", StorageAccessConfig.AreaScope.BOTH, west, outside));
        assertFalse(rules.isStationPermitted(east, west));
        var initialCells = rules.workChunks().cells(start);
        int before = rules.getRevision();
        rules.beginProductionRange(start);
        var anchored = rules.workChunks();
        assertNotEquals(before, rules.getRevision());
        assertEquals(start, anchored.productionOrigin());
        for (var feet : List.of(west, east, start.offset(180, 20, 0))) {
            rules.beginProductionRange(feet);
            assertSame(anchored, rules.workChunks());
            assertEquals(initialCells, anchored.cells(feet));
            assertEquals(start, anchored.center(feet));
            for (var port : List.of(west, east)) {
                assertTrue(rules.isStationPermitted(port, feet));
                assertTrue(rules.isStorageReadable(port, feet));
                assertTrue(rules.isStorageWritable(port, feet));
            }
            assertFalse(rules.isStationPermitted(outside, feet));
            assertFalse(rules.isStorageReadable(outside, feet));
        }
        rules.setTransferMode(west, StorageAccessConfig.TransferMode.DEPOSIT_ONLY);
        assertFalse(rules.isStorageReadable(west, east));
        assertTrue(rules.isStorageWritable(west, east));
        rules.setRemoved(List.of(east), false, true);
        assertFalse(rules.isStationPermitted(east, west));
        assertFalse(rules().isStorageReadable(east, west), "Reopening must never restore a running job's anchor");
        int active = rules.getRevision();
        rules.endProductionRange();
        assertNotEquals(active, rules.getRevision());
        assertNull(rules.workChunks().productionOrigin());
        assertEquals(east, rules.workChunks().center(east));
        assertFalse(rules.isStorageReadable(east, west));
        assertTrue(rules.isStorageReadable(outside, east));
        int idle = rules.getRevision();
        rules.endProductionRange();
        assertEquals(idle, rules.getRevision());
    }

    @Test void changeOfChunkCountAndDoubleChestRulesStillApplyDuringProduction() {
        var rules = rules();
        var home = new BlockPos3(-1, 64, -1);
        var moved = home.offset(112, 0, 0);
        var distant = home.offset(64, 0, 0);
        rules.beginProductionRange(home);
        assertTrue(rules.isStorageReadable(distant, moved));
        rules.setWorkRange(WorkRange.THREE);
        assertFalse(rules.isStorageReadable(distant, moved));
        assertTrue(rules.isStorageReadable(home, moved));
        assertFalse(rules.isStorageReadable(moved, moved));
        var edge = home.offset(16, 0, 0);
        assertTrue(rules.isStorageReadable(edge, moved));
        rules.rememberChestPartner(edge, edge.offset(1, 0, 0));
        assertFalse(rules.isStorageReadable(edge, moved));
        assertTrue(rules.isStorageReadable(WorldStation.AE2_WIRELESS_POS, moved));
        assertNull(rules.workChunks().center(null));
        rules.endProductionRange();
        assertFalse(rules.isStorageReadable(home, moved));
        assertTrue(rules.isStorageReadable(moved, moved));
    }

    @Test void productionDoesNotReplaceOrFreezeTheTeamClaimsSnapshot() {
        var rules = rules();
        var home = new BlockPos3(1, 64, 1);
        var remote = home.offset(1024, 0, 0);
        rules.beginProductionRange(home);
        assertTrue(rules.setUseClaims(true));
        var waiting = rules.workChunks();
        rules.beginProductionRange(home);
        assertSame(waiting, rules.workChunks());
        assertFalse(rules.isStorageReadable(home, home));
        assertTrue(rules.updateClaims(waiting, java.util.Set.of(WorkChunks.Cell.at(remote))));
        assertTrue(rules.isStorageReadable(remote, home));
        assertFalse(rules.isStationPermitted(home, home));
        var withClaims = rules.workChunks();
        rules.endProductionRange();
        assertSame(withClaims, rules.workChunks());
        assertTrue(rules.updateClaims(withClaims, java.util.Set.of()));
        assertFalse(rules.isStorageReadable(remote, remote));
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
