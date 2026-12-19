package com.gtnhrts.world;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MultiblockPowerTest {
    private static final BlockPos3 A = new BlockPos3(10, 70, 6);
    private static final BlockPos3 B = new BlockPos3(11, 70, 6);

    @Test
    void aSecondPhysicalHatchEnablesTheNextTier() {
        for (int tier = 1; tier <= 5; tier++) {
            long voltage = 8L << (2 * tier);
            MultiblockPower power = new MultiblockPower();
            power.add(A, voltage, 2);
            assertEquals(tier, power.processingTier());
            assertTrue(power.needsScan());
            power.add(new BlockPos3(10, 70, 6), voltage, 2);
            assertEquals(tier, power.processingTier());
            power.add(B, voltage, 2);
            assertEquals(tier + 1, power.processingTier());
            assertFalse(power.needsScan());
        }
    }

    @Test
    void capacityRoundsDownAndRespectsWorkingAmperage() {
        MultiblockPower low = new MultiblockPower();
        low.add(A, 32, 1);
        low.add(B, 32, 1);
        assertEquals(1, low.processingTier());
        MultiblockPower three = new MultiblockPower();
        three.add(A, 32, 2);
        three.add(B, 32, 2);
        three.add(new BlockPos3(12, 70, 6), 32, 2);
        assertEquals(2, three.processingTier());
        three.add(null, 8192, 2);
        three.add(new BlockPos3(13, 70, 6), 8192, 0);
        assertEquals(2, three.processingTier());
    }

    @Test
    void heatUsesControllerReadingFirstAndCombinedVoltageAsFallback() {
        MultiblockPower power = new MultiblockPower();
        power.add(A, 32, 2);
        assertEquals(1701, power.blastFurnaceHeat(0, 1801));
        power.add(B, 32, 2);
        assertEquals(1801, power.blastFurnaceHeat(0, 1801));
        assertEquals(2700, power.blastFurnaceHeat(2700, 1801));
        MultiblockPower higher = new MultiblockPower();
        higher.add(A, 128, 2);
        higher.add(B, 128, 2);
        assertEquals(1901, higher.blastFurnaceHeat(0, 1801));
    }

    @org.junit.jupiter.api.Test
    void hammerIncludesBusesInFrontOfRecessedController() {
        org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{8, 12, 63, 69, 19, 23},
                GtMachineInspector.MultiblockEnvelopePolicy.computeEnvelopeBounds(10, 64, 20, 0, 1,
                        "MTESteamForgeHammer", "gt.recipe.hammer"));
    }
}
