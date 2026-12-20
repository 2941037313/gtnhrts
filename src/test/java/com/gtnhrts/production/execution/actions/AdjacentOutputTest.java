package com.gtnhrts.production.execution.actions;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AdjacentOutputTest {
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
