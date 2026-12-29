package com.gtnhrts.building.power;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** S4 蒸汽探针的纯逻辑部分：锅炉/蒸汽罐类名判别、锅炉额定产汽表、源候选可用性（无头、无 MC/GT）。 */
class GtSteamProbeTest {
    private static final BlockPos3 POS = new BlockPos3(3, 64, -7);

    @Test
    void boilerClassRuleMatchesInspectPowerBudget() {
        String[] boilers = {
                "MTEBoilerBronze", "MTEBoilerSteel", "MTEBoilerLava", "MTEBoilerSolar", "MTEBoilerSolarSteel",
                "MTELargeBoiler", "MTELargeBoilerBronze", "MTELargeBoilerSteel", "MTELargeBoilerTitanium",
                "MTELargeBoilerTungstenSteel", "MTEThermalBoiler", "MTEAdvancedBoilerLV", "MTEAdvancedBoilerHV"
        };
        for (String n : boilers) {
            assertEquals(SteamSourceCandidate.Kind.BOILER, GtSteamProbe.sourceKindOf(n), n);
            assertTrue(SteamMath.isGtBoilerClass(n), n);
        }
        assertEquals(SteamSourceCandidate.Kind.BOILER, GtSteamProbe.sourceKindOf("TileBoilerFireboxSolid"));
        assertEquals(SteamSourceCandidate.Kind.BOILER, GtSteamProbe.sourceKindOf("TileBoilerFireboxLiquid"));
    }

    @Test
    void tankClassRuleAndNonSources() {
        String[] tanks = {"MTEDigitalTankBase", "MTESuperTank", "MTEQuantumTank", "MTETieredTank", "MTEBasicTank"};
        for (String n : tanks) {
            assertEquals(SteamSourceCandidate.Kind.STEAM_TANK, GtSteamProbe.sourceKindOf(n), n);
        }
        assertNull(GtSteamProbe.sourceKindOf("MTEBasicMachineBronze"));
        assertNull(GtSteamProbe.sourceKindOf("MTESteamFurnaceBronze"));
        assertNull(GtSteamProbe.sourceKindOf("MTESteamFurnaceMulti"));
        assertNull(GtSteamProbe.sourceKindOf("MTEFluidPipe"));
        assertNull(GtSteamProbe.sourceKindOf("MTECable"));
        assertNull(GtSteamProbe.sourceKindOf(""));
        assertNull(GtSteamProbe.sourceKindOf(null));
        assertFalse(SteamMath.isGtBoilerClass(null));
    }

    @Test
    void boilerRatingTableMatchesTheInspector() {
        assertEquals(4000, SteamMath.ratedBoilerSteamLt("MTELargeBoilerTungstenSteel", 0));
        assertEquals(2000, SteamMath.ratedBoilerSteamLt("MTELargeBoilerTitanium", 0));
        assertEquals(1200, SteamMath.ratedBoilerSteamLt("MTELargeBoilerSteel", 0));
        assertEquals(800, SteamMath.ratedBoilerSteamLt("MTELargeBoilerBronze", 0));
        assertEquals(800, SteamMath.ratedBoilerSteamLt("MTELargeBoilerBronzeLegacy", 0));
        assertEquals(18, SteamMath.ratedBoilerSteamLt("MTEBoilerSolarSteel", 0));
        assertEquals(30, SteamMath.ratedBoilerSteamLt("MTEBoilerLava", 0));
        assertEquals(15, SteamMath.ratedBoilerSteamLt("MTEBoilerSteel", 0));
        assertEquals(6, SteamMath.ratedBoilerSteamLt("MTEBoilerBronze", 0));
        assertEquals(6, SteamMath.ratedBoilerSteamLt("MTEBoilerSolar", 0));
        assertEquals(6, SteamMath.ratedBoilerSteamLt(null, 0));
        // metaTileId overrides from the same table
        assertEquals(18, SteamMath.ratedBoilerSteamLt("MTEBoilerUnknown", 114));
        assertEquals(30, SteamMath.ratedBoilerSteamLt("MTEBoilerUnknown", 102));
        assertEquals(15, SteamMath.ratedBoilerSteamLt("MTEBoilerUnknown", 101));
        assertEquals(6, SteamMath.ratedBoilerSteamLt("MTEBoilerUnknown", 105));
        // 6 L/t = 120 L/s: small coal boiler convention
        assertEquals(SteamMath.RAILCRAFT_FIREBOX_LT, 180);
    }

    @Test
    void boilerCandidatesAreAvailableByRatingEvenWhenColdButTanksNeedStoredSteam() {
        SteamSourceCandidate hot = SteamSourceCandidate.boiler(POS, 120L, 500L, true);
        assertTrue(hot.available());
        assertTrue(hot.active);
        assertTrue(hot.sustained);
        assertEquals(0, hot.kindPriority());

        SteamSourceCandidate cold = SteamSourceCandidate.boiler(POS, 120L, 0L, false);
        assertTrue(cold.available(), "a cold boiler can be fuelled later; active is only a hint");
        assertFalse(cold.active);
        assertFalse(cold.sustained);

        assertFalse(SteamSourceCandidate.boiler(POS, 0L, 1000L, true).available(), "zero rating is not a candidate");
        assertFalse(SteamSourceCandidate.boiler(POS, -5L, 1000L, true).available(), "negative rating clamped/denied");

        SteamSourceCandidate tank = SteamSourceCandidate.tank(POS, 1000L, PowerDirs.ALL);
        assertEquals(SteamMath.TANK_OUTPUT_LT, tank.ratedLt, "tank candidate output capped at 64 L/t");
        assertEquals(1000L, tank.storedLt);
        assertTrue(tank.available());
        assertTrue(tank.sustained);
        assertEquals(1, tank.kindPriority());

        SteamSourceCandidate smallTank = SteamSourceCandidate.tank(POS, 10L, PowerDirs.ALL);
        assertEquals(10L, smallTank.ratedLt);
        assertTrue(smallTank.available());

        SteamSourceCandidate emptyTank = SteamSourceCandidate.tank(POS, 0L, PowerDirs.ALL);
        assertEquals(0L, emptyTank.ratedLt);
        assertFalse(emptyTank.available());
        assertFalse(SteamSourceCandidate.of(POS, SteamSourceCandidate.Kind.STEAM_TANK, 50L, 0L, false,
                PowerDirs.ALL, false).available());
        SteamSourceCandidate negative = SteamSourceCandidate.of(POS, SteamSourceCandidate.Kind.BOILER, -1L, -3L,
                false, 0, false);
        assertEquals(0L, negative.ratedLt);
        assertEquals(0L, negative.storedLt);
        assertEquals(PowerDirs.ALL, negative.outputMask, "empty mask falls back to all six faces");
    }

    @Test
    void usableSteamCapacityFollowsTheSafetyFactor() {
        SteamSourceCandidate boiler = SteamSourceCandidate.boiler(POS, 120L, 0L, true);
        assertEquals(120L, boiler.usableLt(1.0));
        assertEquals(96L, boiler.usableLt(0.8));
        assertEquals(60L, boiler.usableLt(0.5));
        assertEquals(1L, SteamSourceCandidate.boiler(POS, 1L, 0L, true).usableLt(0.1), "never rounds a live source to 0");
        assertEquals(0L, boiler.usableLt(0.0));
        assertEquals(0L, SteamSourceCandidate.boiler(POS, 0L, 0L, true).usableLt(1.0));
        assertEquals(0L, SteamSourceCandidate.tank(POS, 0L, PowerDirs.ALL).usableLt(1.0));

        assertEquals(3L, SteamMath.usableLt(4L, 0.8));
        assertEquals(120L, SteamMath.usableLt(120L, 1.5), "safety above 1 never exceeds rated");
        assertEquals(0L, SteamMath.usableLt(0L, 1.0));
        assertEquals(0L, SteamMath.usableLt(10L, 0.0));
        assertEquals(63L, SteamMath.usableLt(64L, 0.99), "floor(64×0.99)=63");
    }

    @Test
    void outputMaskHandlingAndCopyHelpers() {
        int mask = PowerDirs.bit(PowerDirs.UP) | PowerDirs.bit(PowerDirs.NORTH);
        SteamSourceCandidate c = SteamSourceCandidate.boiler(POS, 120L, 0L, true, mask);
        assertEquals(mask, c.outputMask);
        assertTrue(c.allowsSide(PowerDirs.UP));
        assertTrue(c.allowsSide(PowerDirs.NORTH));
        assertFalse(c.allowsSide(PowerDirs.DOWN));
        assertFalse(c.allowsSide(99));
        SteamSourceCandidate other = c.withOutputMask(PowerDirs.bit(PowerDirs.DOWN));
        assertEquals(PowerDirs.bit(PowerDirs.DOWN), other.outputMask);
        assertEquals(mask, c.outputMask, "immutable");
        assertEquals(240L, c.withRatedLt(240L).ratedLt);
        assertEquals(77L, c.withStoredLt(77L).storedLt);
        assertEquals(120L, c.ratedLt);
        assertTrue(c.toString().contains("BOILER"));
    }

    @Test
    void steamMathCeilAndSaturationHelpers() {
        assertEquals(0L, SteamMath.ceilDiv(0L, 10L));
        assertEquals(5L, SteamMath.ceilDiv(1000L, 200L));
        assertEquals(7L, SteamMath.ceilDiv(1000L, 150L));
        assertEquals(1L, SteamMath.ceilDiv(1L, 1000L));
        assertEquals(Long.MAX_VALUE, SteamMath.ceilDiv(Long.MAX_VALUE, 1L));
        assertEquals(64L, SteamMath.clamp(100L, 32L, 64L));
        assertEquals(32L, SteamMath.clamp(1L, 32L, 64L));
        assertEquals(64L, SteamMath.clamp(500L, 32L, 64L));
        assertEquals(Long.MAX_VALUE, SteamMath.saturatingAdd(Long.MAX_VALUE, 5L));
        assertEquals(Long.MAX_VALUE, SteamMath.saturatingMul(Long.MAX_VALUE, 8L));
        assertEquals(0L, SteamMath.saturatingMul(0L, Long.MAX_VALUE));
        assertEquals(24L, SteamMath.saturatingMul(3L, 8L));
    }
}
