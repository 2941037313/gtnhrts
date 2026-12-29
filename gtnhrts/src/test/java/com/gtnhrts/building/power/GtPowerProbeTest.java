package com.gtnhrts.building.power;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P1：GtPowerProbe 的类名规则（与 inspectPowerBudget 同源）与候选构造（无头、无 MC/GT）。 */
class GtPowerProbeTest {
    private static final BlockPos3 POS = new BlockPos3(3, 64, -7);
    private static final SourceCandidate.Kind GENERATOR = SourceCandidate.Kind.GENERATOR;

    @Test
    void classRuleMatchesTheOldInspectPowerBudgetPredicate() {
        String[] names = {
                "MTEDieselGenerator", "MTEGasTurbine", "MTEBasicGenerator", "MTEHatchDynamo",
                "MTEBatteryBuffer", "MTEBatteryBuffer_LV", "MTETransformer", "MTETransformerHV",
                "MTECreativeEnergy", "MTEDebugPowerGenerator", "MTEInfinityEnergy", "MTESolarGenerator",
                "MTEBasicMachine", "MTEBasicMachineBronze", "MTEFluidPipe", "MTECable",
                "MTEBoilerBronze", "MTESteamTurbine", "MTEWetTransformer", "MTELargeTurbineSteam",
                "mystery", "", null
        };
        for (String n : names) {
            boolean oldRule = n != null && (n.contains("Generator") || n.contains("Turbine")
                    || n.contains("HatchDynamo") || n.contains("BatteryBuffer") || n.contains("Transformer")
                    || n.contains("CreativeEnergy") || n.contains("DebugPower") || n.contains("InfinityEnergy"));
            assertEquals(oldRule, GtPowerProbe.kindOfClass(n) != null, "class rule drifted for " + n);
        }
        assertEquals(SourceCandidate.Kind.GENERATOR, GtPowerProbe.kindOfClass("MTEDieselGenerator"));
        assertEquals(SourceCandidate.Kind.TURBINE, GtPowerProbe.kindOfClass("MTEGasTurbine"));
        assertEquals(SourceCandidate.Kind.TURBINE, GtPowerProbe.kindOfClass("MTESteamTurbineGenerator"));
        assertEquals(SourceCandidate.Kind.BATTERY_BUFFER, GtPowerProbe.kindOfClass("MTEBatteryBuffer"));
        assertEquals(SourceCandidate.Kind.TRANSFORMER, GtPowerProbe.kindOfClass("MTETransformer"));
        assertEquals(SourceCandidate.Kind.TRANSFORMER, GtPowerProbe.kindOfClass("MTETransformerGenerator"),
                "Transformer-containing classes are excluded from the budget generator count");
        assertEquals(SourceCandidate.Kind.GENERATOR, GtPowerProbe.kindOfClass("MTECreativeEnergy"));
        assertEquals(SourceCandidate.Kind.GENERATOR, GtPowerProbe.kindOfClass("MTEDebugPowerGenerator"));
        assertEquals(SourceCandidate.Kind.GENERATOR, GtPowerProbe.kindOfClass("MTEHatchDynamo"));
        assertNull(GtPowerProbe.kindOfClass("MTEBasicMachine"));
        assertNull(GtPowerProbe.kindOfClass("MTECable"));
    }

    @Test
    void onlyNonBufferNonTransformerKindsCountInTheBudgetGeneratorTotals() {
        assertTrue(GtPowerProbe.countsAsBudgetGenerator(SourceCandidate.Kind.GENERATOR));
        assertTrue(GtPowerProbe.countsAsBudgetGenerator(SourceCandidate.Kind.TURBINE));
        assertFalse(GtPowerProbe.countsAsBudgetGenerator(SourceCandidate.Kind.BATTERY_BUFFER));
        assertFalse(GtPowerProbe.countsAsBudgetGenerator(SourceCandidate.Kind.TRANSFORMER));
        assertFalse(GtPowerProbe.countsAsBudgetGenerator(null));
    }

    @Test
    void generatorNeedsActiveOrBufferedEnergy() {
        assertNull(GtPowerProbe.candidate(POS, GENERATOR, 32, 1, 0, false, PowerDirs.ALL),
                "inactive generator with no stored EU must not be a candidate");

        SourceCandidate active = GtPowerProbe.candidate(POS, GENERATOR, 32, 1, 0, true, PowerDirs.ALL);
        assertNotNull(active);
        assertEquals(POS, active.pos);
        assertEquals(32, active.voltage);
        assertEquals(1, active.amps);
        assertEquals(32L, active.ratedEuT);
        assertTrue(active.producing);
        assertTrue(active.sustained);
        assertTrue(active.available());

        SourceCandidate buffered = GtPowerProbe.candidate(POS, GENERATOR, 128, 2, 1000, false, PowerDirs.ALL);
        assertNotNull(buffered);
        assertFalse(buffered.producing, "active flag must be preserved");
        assertFalse(buffered.sustained, "a non-running generator is not known to be fueling");
        assertEquals(1000L, buffered.storedEu);
        assertEquals(256L, buffered.ratedEuT, "rated = V*A, independent of the internal buffer");
        assertTrue(buffered.available(), "an internal buffer can still serve as a source");
    }

    @Test
    void batteryNeedsAtLeastOneAmpOfStoredEu() {
        assertNull(GtPowerProbe.candidate(POS, SourceCandidate.Kind.BATTERY_BUFFER, 32, 1, 31, false,
                PowerDirs.ALL));
        SourceCandidate ok = GtPowerProbe.candidate(POS, SourceCandidate.Kind.BATTERY_BUFFER, 32, 1, 32, false,
                PowerDirs.ALL);
        assertNotNull(ok);
        assertFalse(ok.producing);
        assertTrue(ok.sustained, "battery sustained = storedEu > 0");
        assertEquals(32L, ok.storedEu);
    }

    @Test
    void transformerRequiresActiveOrStoredEnergy() {
        assertNull(GtPowerProbe.candidate(POS, SourceCandidate.Kind.TRANSFORMER, 128, 1, 0, false, PowerDirs.ALL));
        SourceCandidate active = GtPowerProbe.candidate(POS, SourceCandidate.Kind.TRANSFORMER, 128, 1, 0, true,
                PowerDirs.ALL);
        assertNotNull(active);
        assertTrue(active.sustained);
        SourceCandidate buffered = GtPowerProbe.candidate(POS, SourceCandidate.Kind.TRANSFORMER, 128, 1, 5, false,
                PowerDirs.ALL);
        assertNotNull(buffered);
        assertTrue(buffered.sustained);
    }

    @Test
    void candidateKeepsOutputMaskAndClampsHugeValues() {
        int mask = PowerDirs.bit(PowerDirs.UP) | PowerDirs.bit(PowerDirs.NORTH);
        SourceCandidate c = GtPowerProbe.candidate(POS, GENERATOR, Long.MAX_VALUE, Long.MAX_VALUE, -5,
                true, mask);
        assertNotNull(c);
        assertEquals(Integer.MAX_VALUE, c.voltage);
        assertEquals(Integer.MAX_VALUE, c.amps);
        assertEquals(0L, c.storedEu, "negative stored EU is clamped to 0");
        assertEquals(mask, c.outputMask);

        assertNull(GtPowerProbe.candidate(null, GENERATOR, 32, 1, 0, true, PowerDirs.ALL));
        assertNull(GtPowerProbe.candidate(POS, null, 32, 1, 0, true, PowerDirs.ALL));
        assertNull(GtPowerProbe.candidate(POS, GENERATOR, 0, 1, 0, true, PowerDirs.ALL));
        assertNull(GtPowerProbe.candidate(POS, GENERATOR, 32, 0, 0, true, PowerDirs.ALL));
    }
}
