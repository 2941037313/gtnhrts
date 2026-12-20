package com.gtnhrts.production.recipe;

import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CropSeedKeyTest {
    @Test void keepsScanSeparateForOtherwiseIdenticalSeeds() {
        String old = "#seed=cropsnh:stickyReed,12,11,0";
        NBTTagCompound bag = CropSeedKey.decode(old);
        assertNotNull(bag);
        assertFalse(bag.getBoolean("scan"));
        assertEquals(old, CropSeedKey.suffix(bag));
        bag.setBoolean("scan", true);
        String scanned = CropSeedKey.suffix(bag);
        assertEquals(old + ",1", scanned);
        NBTTagCompound preview = CropSeedKey.decode(scanned);
        assertTrue(preview.getBoolean("scan"));
        assertEquals("cropsnh:stickyReed", preview.getString("crop"));
        assertEquals(0, preview.getByte("re"));
        assertEquals(scanned, CropSeedKey.suffix(preview));
    }

    @Test void rejectsMalformedBags() {
        assertNull(CropSeedKey.decode("#seed=,2,3,4"));
        assertNull(CropSeedKey.decode("#seed=reed,2,3,4,2"));
        assertNull(CropSeedKey.decode("#seed=reed,2,3,999"));
    }
}
