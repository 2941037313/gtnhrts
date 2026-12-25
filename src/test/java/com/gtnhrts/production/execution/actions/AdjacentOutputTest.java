package com.gtnhrts.production.execution.actions;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AdjacentOutputTest {
    @Test void stockAlreadyPresentIsExcludedBeforeCheckingTheRemainingYield() {
        assertEquals(3, AdjacentOutput.available(43, 40, 16, 13));
        assertEquals(3, AdjacentOutput.available(44, 40, 16, 13));
        assertEquals(0, AdjacentOutput.available(40, 40, 16, 16));
        assertEquals(Integer.MAX_VALUE - 1, AdjacentOutput.available(Integer.MAX_VALUE, 0, Integer.MAX_VALUE, 1));
    }

    @Test
    void cleanupRequiresMatchingChangesInBothInventories() {
        assertTrue(IdleOutputCleanup.transferConfirmed(36, 36, 36));
        assertTrue(IdleOutputCleanup.transferConfirmed(7, 7, 36));
        assertFalse(IdleOutputCleanup.transferConfirmed(0, 36, 36));
        assertFalse(IdleOutputCleanup.transferConfirmed(36, 0, 36));
        assertFalse(IdleOutputCleanup.transferConfirmed(35, 36, 36));
        assertFalse(IdleOutputCleanup.transferConfirmed(37, 37, 36));
        assertFalse(IdleOutputCleanup.transferConfirmed(0, 0, 36));
    }

    @Test void doubleChestRequiresPermissionOnBothSides(@TempDir Path dir) {
        var rules = StorageAccessConfig.createIsolatedForTest(dir.resolve("inventory.properties").toFile());
        var box = new BlockPos3(5, 65, 5);
        var partner = box.offset(1, 0, 0);
        rules.setFilterMode(StorageAccessConfig.StorageFilterMode.BLACKLIST);
        assertTrue(AdjacentOutput.readable(rules, box, null, box, partner));
        rules.setTransferMode(partner, StorageAccessConfig.TransferMode.DEPOSIT_ONLY);
        assertFalse(AdjacentOutput.readable(rules, box, null, box, partner));
        rules.setTransferMode(partner, StorageAccessConfig.TransferMode.FETCH_ONLY);
        assertTrue(AdjacentOutput.readable(rules, box, null, box, partner));
        rules.setFilterMode(StorageAccessConfig.StorageFilterMode.WHITELIST);
        assertFalse(AdjacentOutput.readable(rules, box, null, box, null));
    }

    private static WorldStation furnace(int x, List<BlockPos3> inputs, BlockPos3 output) {
        return WorldStation.gtMultiblock(new BlockPos3(x, 64, 0), "gt.recipe.blastfurnace", "EBF", 3, 1000,
                2801, false, List.of(), inputs, List.of(output), List.of(), List.of());
    }

    @Test void onlyDirectlySharedInputsCanSendProductsToDifferentBuses() {
        var feed = new BlockPos3(1, 64, 1);
        var otherFeed = feed.offset(2, 0, 0);
        var left = feed.offset(-2, 0, 0);
        var right = feed.offset(1, 0, 1);
        var first = furnace(0, List.of(feed), left);
        var second = furnace(2, List.of(feed, otherFeed), right);
        var third = furnace(4, List.of(otherFeed), feed.offset(4, 0, 0));
        var otherMachine = WorldStation.gtMultiblock(feed.offset(0, 0, 3), "gt.recipe.vacuumfreezer", "Freezer",
                3, 1002, 0, false, List.of(), List.of(feed), List.of(feed.offset(0, 0, 4)), List.of(), List.of());
        assertEquals(Map.of(left, first.pos, right, second.pos),
                AdjacentOutput.splitOutputs(first, List.of(first, second, third, otherMachine)));
        assertTrue(AdjacentOutput.splitOutputs(first, List.of(first, third, otherMachine)).isEmpty());
    }

    @Test void onePhysicalOutputKeepsTheStandardCollectionPath() {
        var feed = new BlockPos3(1, 64, 1);
        var shared = feed.offset(0, 0, 1);
        var first = furnace(0, List.of(feed), shared);
        var second = furnace(2, List.of(feed), shared);
        assertTrue(AdjacentOutput.splitOutputs(first, List.of(first, second)).isEmpty());
    }

    @Test void neverConsumesPreexistingStock() {
        assertEquals(0, AdjacentOutput.available(40, -1, 16, 0));
        assertEquals(0, AdjacentOutput.available(40, 40, 16, 0));
        assertEquals(0, AdjacentOutput.available(20, 40, 16, 0));
        assertEquals(3, AdjacentOutput.available(43, 40, 16, 0));
    }

    @Test void repeatedVisitsAndDirectPickupOnlyTakeTheRemainder() {
        assertEquals(6, AdjacentOutput.available(46, 40, 16, 4));
        assertEquals(0, AdjacentOutput.available(40, 40, 16, 10));
        assertEquals(6, AdjacentOutput.available(58, 40, 16, 10));
        assertEquals(0, AdjacentOutput.available(52, 40, 16, 16));
    }
}
