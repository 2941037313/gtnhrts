package com.gtnhrts.world;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MultiblockPowerTest {
    private static final BlockPos3 A = new BlockPos3(10, 70, 6);
    private static final BlockPos3 B = new BlockPos3(11, 70, 6);

    @Test
    void industrialMachinesInTheSameIdBlockStillRequireElectricPower() {
        for (int id : new int[]{31075, 31077, 31050, 31065}) assertFalse(station(id).isSteamMultiblock());
        for (int id : new int[]{31041, 31078, 31080, 31082, 31083, 31084, 31085, 31086, 31087})
            assertTrue(station(id).isSteamMultiblock());
    }

    private static WorldStation station(int id) {
        return WorldStation.gtMultiblock(A, "gt.recipe.hammer", "GT", 3, id, 0, false,
                List.of(), List.of(B), List.of(B.up()), List.of(), List.of());
    }

    @Test
    void twoMvHatchesDisplayTheirActualSupplyAndStillRunHv() {
        var power = new MultiblockPower();
        power.add(A, 128, 2);
        power.add(B, 128, 2);
        assertEquals("4A MV", power.supplyLabel());
        assertEquals(3, power.processingTier());
        assertEquals(List.of("gt:supply=4A MV"), power.withSupply(List.of()));
        power.add(new BlockPos3(2, 1, 0), 512, 2);
        assertEquals("", power.supplyLabel());
    }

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

    @Test void hammerPortsAreRestrictedToItsFortyTwoReplaceableCasings() {
        String hammer = "MTESteamForgeHammer";
        assertTrue(GtMachineInspector.MultiblockEnvelopePolicy.steamBody(hammer));
        int count = 0;
        for (int a = -3; a <= 3; a++) for (int b = -6; b <= 2; b++) for (int c = -2; c <= 4; c++) {
            if (GtMachineInspector.MultiblockEnvelopePolicy.steamPort(hammer, false, a, b, c)) count++;
        }
        assertEquals(42, count);
        assertTrue(GtMachineInspector.MultiblockEnvelopePolicy.steamPort(hammer, false, 0, 1, -1));
        assertTrue(GtMachineInspector.MultiblockEnvelopePolicy.steamPort(hammer, false, 2, -3, 1));
        assertFalse(GtMachineInspector.MultiblockEnvelopePolicy.steamPort(hammer, false, 0, 0, 0));
        assertFalse(GtMachineInspector.MultiblockEnvelopePolicy.steamPort(hammer, false, 0, -2, 1));
        assertFalse(GtMachineInspector.MultiblockEnvelopePolicy.steamPort(hammer, false, 2, 1, -1));
    }
}
